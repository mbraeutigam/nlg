"""Lab test of the light rays (modules/light_rays/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

W, H = 96, 64


def _grid():
    yy, xx = np.mgrid[0:H, 0:W]
    px = np.stack([xx + 0.5, yy + 0.5], axis=-1)
    return px / [W, H], px


def _run(scene, **u):
    p, px = _grid()
    u = dict({"amount": 1.0, "threshold": 1.0, "length": 1.0, "sun_x": 0.5, "sun_y": 0.25, "width": W, "height": H,
              "scene": scene}, **u)
    return reg.LAB["light_rays"].scene_light(scene.copy(), {"p": p, "px": px}, u)


def _sky():
    s = np.full((H, W, 3), 0.1)
    s[:24] = 3.0  # bright sky above
    s[20:28, 20:76] = 0.05  # a dark occluder (cloud bank) with a gap
    s[20:28, 44:52] = 3.0
    return s


def test_off_is_identity():
    s = _sky()
    p, px = _grid()
    lab = reg.LAB["light_rays"]
    u = {"amount": 0.0, "threshold": 1.0, "length": 1.0, "sun_x": 0.5, "sun_y": 0.25, "width": W, "height": H,
         "scene": s}
    assert lab.scene_light(s, {"p": p, "px": px}, u) is s
    assert np.array_equal(reg.apply_hook("scene.light", s, {"p": p, "px": px}, {"width": W, "height": H, "scene": s}), s)


def test_shaft_through_the_gap():
    s = _sky()
    out = _run(s)
    add = out[..., 1] - s[..., 1]
    assert np.all(add >= 0.0)  # light is only added
    assert add[50, 48] > 1.5 * add[50, 30] and add[50, 48] > 1.5 * add[50, 66]  # below the gap a shaft, beside it shade
    assert _run(s, threshold=3.0)[..., 1].max() == s[..., 1].max()  # nothing above the threshold, nothing added
    np.testing.assert_allclose(_run(s, amount=2.0) - s, 2.0 * (out - s), rtol=1e-9, atol=1e-12)


def test_length_and_sun_position():
    s = _sky()
    short = _run(s, length=0.2)[..., 1] - s[..., 1]
    long = _run(s)[..., 1] - s[..., 1]
    assert short[60, 48] < 0.5 * long[60, 48]  # far from the gap only the long rays arrive
    moved = _run(s, sun_x=0.2)[..., 1] - s[..., 1]
    assert moved[50, 48] < 0.5 * long[50, 48] and moved[50, 20] > long[50, 20]  # the shaft tilts away from the sun


def test_depth_and_orientation():
    from nlglab import scene_depth
    s = _sky()
    near = _run(s, depth=np.ones((4, 4)))[..., 1] - s[..., 1]
    far = _run(s, depth=np.zeros((4, 4)))[..., 1] - s[..., 1]
    assert far[50, 48] > 3.0 * near[50, 48]  # more haze in front of far objects
    lab = reg.LAB["light_rays"]
    np.testing.assert_allclose(lab.sun_uv(0.2, 0.1, 6, 1.0, 1.0), [0.1, 0.8])  # top of the photo at the left
    np.testing.assert_allclose(lab.sun_uv(0.2, 0.1, 8, 1.0, 1.0), [0.9, 0.2])
    np.testing.assert_allclose(lab.sun_uv(0.2, 0.1, 3, 0.5, 1.0), [0.65, 0.9])
    assert scene_depth.NO_DEPTH is not None
