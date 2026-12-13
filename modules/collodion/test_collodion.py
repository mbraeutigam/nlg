"""Lab test of the wet-plate collodion (modules/collodion/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np
import pytest

from nlglab import LAB_ROOT
from nlglab.gen import modules as reg
from nlglab.presets import PresetLibrary
from nlglab.preview import PreviewRenderer, bake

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
