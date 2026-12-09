"""Lab test of the coma (modules/coma/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np
import pytest

from nlglab.gen import modules as reg

W, H = 640, 480
CX, CY = W // 2, H // 2  # pixel (320, 240): its center lies 0.5 px off the image center


def _grid():
    yy, xx = np.mgrid[0:H, 0:W]
    px = np.stack([xx + 0.5, yy + 0.5], axis=-1)
    return px / [W, H], px


def _u(scene, **over):
    u = {"amount": 0.0, "length": 0.06, "width": W, "height": H, "scene": scene}
    u.update(over)
    return u


def _points(*xy, value=1000.0):
    s = np.zeros((H, W, 3), np.float32)
    for x, y in xy:
        s[y, x] = value
    return s


def _run(scene, **over):
    p, px = _grid()
    return reg.LAB["coma"].scene_light(scene, {"p": p, "px": px}, _u(scene, **over))[..., 1].astype(np.float64)


def _moments(img, x0, y0, rad=30):
    """Mass, centroid offset, extent and third moment of the light around (x0, y0), along the radial direction e (from
    the image center to the point) and the tangential direction."""
    y, x = np.mgrid[y0 - rad : y0 + rad + 1, x0 - rad : x0 + rad + 1]
    v = img[y0 - rad : y0 + rad + 1, x0 - rad : x0 + rad + 1]
    e = np.array([x0 + 0.5 - W / 2, y0 + 0.5 - H / 2])
    e /= np.linalg.norm(e)
    dr = (x - x0) * e[0] + (y - y0) * e[1]
    dt = -(x - x0) * e[1] + (y - y0) * e[0]
    m = v.sum()
    cr, ct = (v * dr).sum() / m, (v * dt).sum() / m
    lit = v > 1e-3 * v.max()
    return {"mass": m, "cr": cr, "ct": ct, "out": dr[lit].max(), "in": -dr[lit].min(),
            "skew_r": (v * (dr - cr) ** 3).sum() / m, "skew_t": (v * (dt - ct) ** 3).sum() / m}


def test_off_is_identity():
    p, px = _grid()
    scene = _points((600, CY))
    out = reg.LAB["coma"].scene_light(scene, {"p": p, "px": px}, _u(scene))
    assert np.array_equal(out, scene)
    s = {"width": W, "height": H, "scene": scene}
    assert np.array_equal(reg.apply_hook("scene.light", scene, {"p": p, "px": px}, s), scene)


def test_point_in_the_center_stays_round():
    out = _run(_points((CX, CY)), amount=1.0)
    # all light stays within the 3 × 3 pixels around the point (the comet there is shorter than 0.1 px)
    assert out[CY - 1 : CY + 2, CX - 1 : CX + 2].sum() == pytest.approx(1000.0, rel=0.02)
    assert out[CY, CX] > 0.97 * 1000.0
    assert np.abs(out).sum() - np.abs(out[CY - 1 : CY + 2, CX - 1 : CX + 2]).sum() < 1e-6


@pytest.mark.parametrize("x,y", [(600, CY), (40, CY), (560, 420), (90, 60)])
def test_point_near_the_edge_gets_a_radial_tail(x, y):
    out = _run(_points((x, y)), amount=1.0)
    mo = _moments(out, x, y)
    # comet length 3 k |d| with k = 0.06 / 3: about 16 px; head k|d| inwards, tail 2 k|d| outwards
    r_px = np.hypot(x + 0.5 - W / 2, y + 0.5 - H / 2)
    assert mo["out"] >= 0.8 * 0.04 * r_px and mo["out"] > 1.4 * mo["in"]
    assert mo["skew_r"] > 0.0  # the tail points outwards
    # symmetric across the radius (up to the dither noise)
    assert abs(mo["ct"]) < 1.0 and abs(mo["skew_t"]) < 0.1 * mo["skew_r"]
    assert abs(mo["cr"]) < 1.0  # the reference point is the centroid of the comet


def test_comet_grows_with_the_distance_from_the_center():
    out = _run(_points((440, CY), (600, CY)), amount=1.0)
    near, far = _moments(out, 440, CY, rad=30), _moments(out, 600, CY, rad=30)
    ratio = (far["out"] + far["in"]) / (near["out"] + near["in"])
    assert 1.8 < ratio < 3.0  # distance 120 → 280 px: × 2.3


@pytest.mark.parametrize("vf", [False, True])
def test_light_is_conserved(vf):
    # points 60 px apart over the whole frame: exact per tap, but a single bright pixel is reached by only about n
    # (pixel, tap) pairs, so the light of one comet carries a noise of about 1 / √n (±15 % with 32 taps, ±25 % with 12),
    # which averages out over many comets and over larger sources
    pts = [(x, y) for x in range(40, 601, 60) for y in range(40, 441, 60)]
    out = _run(_points(*pts), amount=1.0, viewfinder=vf)
    assert out.sum() == pytest.approx(1000.0 * len(pts), rel=0.04)
    for x, y in pts:
        assert _moments(out, x, y, rad=25)["mass"] == pytest.approx(1000.0, rel=0.5 if vf else 0.3)
    # a uniform field stays uniform (away from the border, where clamp-to-edge applies): normalized weights
    flat = _run(np.ones((H, W, 3), np.float32), amount=1.0, viewfinder=vf)
    np.testing.assert_allclose(flat[30:-30, 30:-30], 1.0, atol=1e-5)


def test_acts_on_all_light_linearly():
    # no threshold and no detection: twice the light gives twice the comet, a faint point gets the same shape
    a = _run(_points((560, 420), value=1.0), amount=0.7)
    b = _run(_points((560, 420), value=2000.0), amount=0.7)
    np.testing.assert_allclose(b, 2000.0 * a, rtol=1e-6, atol=1e-9)


def test_viewfinder_has_the_same_shape():
    photo = _moments(_run(_points((600, CY)), amount=1.0), 600, CY)
    vf = _moments(_run(_points((600, CY)), amount=1.0, viewfinder=True), 600, CY)
    assert vf["skew_r"] > 0.0 and abs(vf["cr"] - photo["cr"]) < 1.0


def test_keeps_earlier_changes():
    lab = reg.LAB["coma"]
    p, px = _grid()
    scene = _points((600, CY))
    xyz = scene + np.float32(0.5)
    out = lab.scene_light(xyz, {"p": p, "px": px}, _u(scene, amount=0.5))
    ref = lab.scene_light(scene, {"p": p, "px": px}, _u(scene, amount=0.5))
    np.testing.assert_allclose(out, ref + 0.5, atol=1e-3)
