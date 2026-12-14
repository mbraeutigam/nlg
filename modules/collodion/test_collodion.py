"""Lab test of the wet-plate collodion (modules/collodion/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np
import pytest

from nlglab import LAB_ROOT
from nlglab.effects import plate
from nlglab.gen import modules as reg
from nlglab.presets import PresetLibrary
from nlglab.preview import PreviewRenderer, bake
from nlglab.sources.raw import luma_grid

W, H = 120, 80


def _grid():
    yy, xx = np.mgrid[0:H, 0:W]
    px = np.stack([xx + 0.5, yy + 0.5], axis=-1)
    return px / [W, H], px


def _u(**over):
    u = {"amount": 0.0, "ortho": 0.0, "edge": 0.0, "frame_w": 1.0, "frame_h": 1.0, "width": W, "height": H}
    u.update(over)
    return u


def _xyz(rgb):
    lab = reg.LAB["collodion"]
    return np.asarray(rgb, np.float64) @ lab.SRGB_TO_XYZ.T


def test_off_is_identity():
    p, px = _grid()
    xyz = np.full((H, W, 3), 0.3, np.float32)
    assert reg.LAB["collodion"].exposure_light(xyz, {"p": p, "px": px}, _u(edge=1.0)) is xyz
    s = {"width": W, "height": H}
    assert np.array_equal(reg.apply_hook("exposure.light", xyz, {"p": p, "px": px}, s), xyz)


def test_red_dark_blue_bright_output_neutral():
    lab = reg.LAB["collodion"]
    p = np.full((3, 2), 0.5)
    ctx = {"p": p, "px": p * [W, H]}
    # red, blue and gray light of the same luminance Y = 0.2
    rgb = np.array([[0.2 / 0.2126, 0.0, 0.0], [0.0, 0.0, 0.2 / 0.0722], [0.2, 0.2, 0.2]])
    out = lab.exposure_light(_xyz(rgb), ctx, _u(amount=1.0))
    y = out[:, 1]
    assert y[0] < 0.01 * y[2]  # red: almost no exposure
    assert y[1] > 5.0 * y[2]  # blue: far more than gray
    np.testing.assert_allclose(y[2], 0.2, rtol=1e-3)  # neutral gray stays
    # output is neutral light (D65 white): chromaticity equal for all three
    np.testing.assert_allclose(out / out[:, 1:2], np.tile(lab.WHITE, (3, 1)), rtol=1e-9)


def test_ortho_sees_green():
    lab = reg.LAB["collodion"]
    p = np.full((1, 2), 0.5)
    ctx = {"p": p, "px": p * [W, H]}
    green = _xyz([[0.0, 0.2 / 0.7152, 0.0]])
    blue_only = lab.exposure_light(green, ctx, _u(amount=1.0, ortho=0.0))[0, 1]
    ortho = lab.exposure_light(green, ctx, _u(amount=1.0, ortho=1.0))[0, 1]
    assert ortho > 3.0 * blue_only
    for o in (0.0, 0.5, 1.0):
        np.testing.assert_allclose(lab.weights(o).sum(), 1.0)


def test_plate_edge_dark_and_wavy():
    lab = reg.LAB["collodion"]
    p, px = _grid()
    xyz = np.broadcast_to(_xyz([0.5, 0.5, 0.5]), (H, W, 3)).copy()
    out = lab.exposure_light(xyz, {"p": p, "px": px}, _u(amount=1.0, edge=1.0))
    np.testing.assert_allclose(out[H // 2, W // 2], xyz[H // 2, W // 2], rtol=1e-3)  # center unchanged
    ratio = out[..., 1] / xyz[..., 1]
    assert ratio[0].max() < 0.2 and ratio[:, 0].max() < 0.2  # border: little exposure
    # wavy: the width of the dark border changes along the edge
    width = (ratio[:, : W // 2] < 0.5).sum(axis=1)[H // 4 : 3 * H // 4]
    assert width.max() > width.min() + 1


# --- One emulsion: no color from the film -------------------------------------------------------------------------------

LIB = PresetLibrary(LAB_ROOT)
CA = {"lateral_ca.strength": 60.0, "lateral_ca.center": 0.03, "lateral_ca.type": 1.0, "lateral_ca.profile": 0.5,
      "grain.strength": 0.0}
PLATE = {"collodion.amount": 1.0, "collodion.edge": 0.0}
EDGES = {"black_white": ([0.02] * 3, [0.8] * 3), "yellow_blue": ([0.7, 0.5, 0.05], [0.05, 0.1, 0.6]),
         "red_cyan": ([0.6, 0.03, 0.03], [0.1, 0.5, 0.5])}


def _corner(colors):
    """Disc near the corner: edge between two linear sRGB colors in every direction."""
    yy, xx = np.mgrid[0:160, 0:240] + 0.5
    r = 0.5 * (1.0 + np.tanh(np.hypot(xx - 225.0, yy - 148.0) - 22.0))
    a, b = (np.asarray(c) for c in colors)
    return _xyz(a + r[..., None] * (b - a))


def _spread(out):
    """Largest difference between the channels in 8-bit sRGB steps."""
    v = np.clip(out, 0.0, 1.0)
    e = 255.0 * np.where(v <= 0.0031308, 12.92 * v, 1.055 * v ** (1.0 / 2.4) - 0.055)
    return float((e.max(axis=-1) - e.min(axis=-1)).max())


@pytest.fixture(scope="module")
def warm200():
    return bake(LIB, "warm200", illuminant="D55", width_px=240, height_px=160)


@pytest.mark.parametrize("edge", EDGES)
@pytest.mark.parametrize("extra", [{}, {"core.strength": 0.5}, {"collodion.ortho": 1.0},
                                   {"edge_smear.amount": 0.5, "fringe.strength": 0.6, "misregister.r_x_um": 300.0}],
                         ids=["plain", "strength", "ortho", "lens"])
def test_no_color_fringes(warm200, edge, extra):
    """Film with lateral CA: the plate has one emulsion, so the edge is displaced and soft, never colored. Before
    13.12.2026 the spread was 72 to 113 steps."""
    scene = _corner(EDGES[edge])
    render = lambda s: PreviewRenderer(warm200).render(scene, settings=CA | s)  # noqa: E731
    assert _spread(render(PLATE | extra)) < 0.5
    assert _spread(render({})) > 20.0  # the film alone has fringes, otherwise the test is empty


def test_one_image_for_all_layers(warm200):
    """The lateral CA makes one image (no print.color involved): displaced, the same for every layer. Off: as before."""
    lab = reg.LAB["lateral_ca"]
    scene = _corner(EDGES["yellow_blue"])
    L = {"xyz": scene, "ca_w": 0.0, "layer": [scene] * 3}
    u = {"strength": 60.0, "center": 0.0, "type": 1.0, "profile": 0.5, "scene": scene, "manifest": warm200.manifest}
    w = reg.LAB["collodion"].plate({"amount": 1.0, "ortho": 0.0})
    one = lab.scene_layers(L, {}, u | {"plate": w})
    assert one["ca_w"] == 0.0 and all(lay is one["xyz"] for lay in one["layer"])
    assert np.abs(one["xyz"] - scene).max() > 0.05
    film = lab.scene_layers(L, {}, u)
    half = lab.scene_layers(L, {}, u | {"plate": (0.5, w[1])})
    off = lab.scene_layers(L, {}, u | {"plate": (0.0, w[1])})
    assert all(np.array_equal(a, b) for a, b in zip(off["layer"], film["layer"]))
    apart = lambda x: np.abs(x["layer"][0] - x["layer"][2]).max()  # noqa: E731
    assert 0.0 < apart(half) < apart(film)


@pytest.mark.parametrize("film, output", [("warm400", None), ("warm400", "print-silk"), ("neon400", None),
                                          ("bright100", None), ("cinemanight400", None), ("standard", None)])
def test_neutral_on_every_output(film, output):
    tables = bake(LIB, film, output, illuminant="D55", width_px=60, height_px=40)
    ramp = np.broadcast_to(np.linspace(0.002, 1.5, 60)[None, :, None] * np.array([1.0, 0.8, 0.6]), (40, 60, 3))
    render = lambda s: PreviewRenderer(tables).render(_xyz(ramp), settings={"grain.strength": 0.0} | s)  # noqa: E731
    assert _spread(render(PLATE)) < 0.5
    # Toning after the plate still colors the image
    assert _spread(render(PLATE | {"split_tone.shadow": 0.5, "split_tone.shadow_hue": 30.0})) > 5.0


def test_paper_keeps_its_color():
    c = np.array([[0.4, 0.35, 0.3]])
    run = lambda kind, a: reg.LAB["collodion"].print_color(c, {}, {"amount": a, "manifest": {"output": {"kind": kind}}})  # noqa: E731
    assert run("paper", 1.0) is c and run("scan", 0.0) is c
    np.testing.assert_allclose(run("scan", 1.0), [[c[0] @ [0.2126, 0.7152, 0.0722]] * 3])


# --- Longer exposure in low light ---------------------------------------------------------------------------------------

DAY = np.array([0.18, 0.18, 0.18])
LAMP = np.array([0.36, 0.14, 0.03])  # warm lamp light: Y = 0.18, hardly any blue


def _grid_of(rgb, f=1.0, n=64):
    """Brightness grid with structure, mean color rgb."""
    yy, xx = np.mgrid[0 : n * 2 // 3, 0:n]
    return (f * 2.0 ** np.sin(xx / 5.0 + yy / 3.0))[..., None] * rgb


def test_dim_ev_counts_darkness_and_color():
    w = plate.plate_weights(0.35)
    day = plate.dim_ev(_grid_of(DAY), w)
    assert abs(day) < 0.15  # enough light of a neutral color: nothing is missing
    np.testing.assert_allclose(plate.dim_ev(_grid_of(DAY, 0.25), w) - day, 2.0, atol=1e-5)  # 2 EV darker
    deficit = np.log2(LAMP @ [0.2126, 0.7152, 0.0722] / (LAMP @ w))
    np.testing.assert_allclose(plate.dim_ev(_grid_of(LAMP), w) - day, 2.0 * deficit, atol=0.02)  # color counts twice
    assert plate.dim_ev(_grid_of(LAMP), plate.plate_weights(1.0)) < plate.dim_ev(_grid_of(LAMP), w)
    assert np.isfinite(plate.dim_ev(np.zeros((4, 6, 3)), w))  # black photo


def test_auto_exposure_only_longer_soft_start_and_limit():
    g = lambda d, a=1.0: np.log2(plate.auto_exposure(a, d))  # noqa: E731
    assert [g(d) for d in (-4.0, 0.0, 1.5)] == [0.0, 0.0, 0.0]
    d = np.linspace(-2.0, 8.0, 400)
    ev = np.array([g(x) for x in d])
    assert (np.diff(ev) >= 0.0).all() and np.diff(ev).max() <= 1.25 * (d[1] - d[0]) + 1e-9  # continuous
    np.testing.assert_allclose(ev.max(), plate.DIM_MAX_EV)
    np.testing.assert_allclose(g(2.4, 0.5), 0.5 * g(2.4))
    assert plate.auto_exposure(0.0, 9.0) == 1.0


def _dim(tables, rgb, settings, **frame):
    """Missing light per module that the renderer hands to the modules (frame entry dim_ev)."""
    seen = []
    r = PreviewRenderer(tables)
    orig = r._settings
    r._settings = lambda *a, **k: seen.append(orig(*a, **k)) or seen[-1]
    r.render(_xyz(rgb).astype(np.float32), settings=settings, **frame)
    return seen[0]["dim_ev"]


@pytest.fixture(scope="module")
def small():
    return bake(LIB, "warm200", illuminant="D55", width_px=120, height_px=80)


def test_measured_once_for_the_module_in_use(small):
    scene = np.broadcast_to(0.3 * LAMP, (H, W, 3))
    w = plate.plate_weights(0.35)
    on = {"collodion.amount": 1.0, "collodion.ortho": 0.35, "collodion.auto_exposure": 0.7}
    booth = {"sequence.interval_s": 1.0, "sequence.kind": 4, "sequence.auto_exposure": 1.0}
    xyz = _xyz(scene)
    rgb = np.stack([luma_grid(xyz[..., c]) for c in range(3)], axis=-1) @ np.linalg.inv(reg.LAB["collodion"].SRGB_TO_XYZ).T
    got = _dim(small, scene, on)
    assert list(got) == ["collodion"]
    np.testing.assert_allclose(got["collodion"], plate.dim_ev(rgb, w), atol=0.01)
    assert _dim(small, scene, on | {"collodion.auto_exposure": 0.0}) == {}
    assert _dim(small, scene, on | {"collodion.amount": 0.0}) == {}
    assert list(_dim(small, scene, booth)) == ["sequence"]
    assert list(_dim(small, scene, on | booth)) == ["collodion"]  # the booth gets the light of the plate
    assert _dim(small, scene, on | booth | {"collodion.auto_exposure": 0.0}) == {}
    assert _dim(small, scene, on, dim_ev=2.0) == {"collodion": 2.0}  # a given number replaces the measurement


def test_size_of_the_image_does_not_matter():
    rng = np.random.default_rng(1)
    big = np.repeat(np.repeat(rng.random((20, 30, 3)) ** 3 * LAMP, 64, axis=0), 64, axis=1)  # 1920 x 1280
    w = plate.plate_weights(0.35)
    ev = []
    for f in (1, 2, 4, 8):
        img = big.reshape(1280 // f, f, 1920 // f, f, 3).mean(axis=(1, 3))
        ev.append(plate.dim_ev(np.stack([luma_grid(img[..., c]) for c in range(3)], axis=-1), w))
    assert max(ev) - min(ev) <= 0.05


def test_day_unchanged_night_longer(small):
    on = {"collodion.amount": 1.0, "collodion.ortho": 0.35, "grain.strength": 0.0}
    ramp = np.linspace(0.3, 1.7, W)[None, :, None]
    render = lambda rgb, **s: PreviewRenderer(small).render(  # noqa: E731
        _xyz(np.broadcast_to(ramp * rgb, (H, W, 3))).astype(np.float32), settings=on | s)
    assert np.array_equal(render(DAY), render(DAY, **{"collodion.auto_exposure": 1.0}))
    night = render(0.4 * LAMP), render(0.4 * LAMP, **{"collodion.auto_exposure": 1.0})
    assert night[1].mean() > 1.3 * night[0].mean()
