"""Lab test of the slide projection (modules/projector/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

H, W = 200, 300
UM = 36000.0 / W  # 35 mm film: long side 36 mm


def _px(h=H, w=W):
    yy, xx = np.mgrid[0:h, 0:w]
    return np.stack([xx.ravel() + 0.5, yy.ravel() + 0.5], axis=1)


def _u(**over):
    u = {"amount": 0.0, "hotspot": 0.4, "warmth": 0.25, "um_per_px": UM, "width": W, "height": H}
    u.update(over)
    return u


def _run(c, **over):
    return reg.LAB["projector"].aging_color(c, {"px": _px()}, _u(**over))


def test_off_is_identity():
    c = np.full((H * W, 3), 0.3, np.float32)
    assert _run(c) is c
    assert _run(c, hotspot=1.0, warmth=1.0) is c  # only amount switches on
    assert np.array_equal(reg.apply_hook("aging.color", c, {"px": _px()}, {"um_per_px": UM, "width": W, "height": H}), c)


def test_lamp_gain_is_planck_3200k_against_d65():
    lab = reg.LAB["projector"]
    np.testing.assert_allclose(lab.LAMP_LOG_GAIN, lab.lamp_log_gain(3200.0), atol=2e-5)
    g = np.exp(lab.LAMP_LOG_GAIN)
    assert g[0] > g[1] > g[2]  # tungsten: red up, blue down
    # warmer lamp, stronger cast; daylight lamp: no cast
    assert lab.lamp_log_gain(2800.0)[2] < lab.LAMP_LOG_GAIN[2]
    np.testing.assert_allclose(lab.lamp_log_gain(6504.0), 0.0, atol=0.02)


def test_warm_shift_keeps_luminance():
    lab = reg.LAB["projector"]
    y = np.array([0.2126, 0.7152, 0.0722])
    for share in (0.1, 0.25, 1.0):
        np.testing.assert_allclose(lab.lamp_gain(share) @ y, 1.0)
    c = np.full((H * W, 3), 0.3, np.float32)
    out = _run(c, amount=1.0, hotspot=0.0, warmth=0.5).reshape(H, W, 3)
    m = out.mean(axis=(0, 1))
    assert m[0] > 0.3 * 1.1 and m[2] < 0.3 * 0.8 and m[0] > m[1] > m[2]
    np.testing.assert_allclose(m @ y, 0.3, rtol=0.01)
    # warmth 0: neutral
    neutral = _run(c, amount=1.0, hotspot=0.0, warmth=0.0).reshape(H, W, 3).mean(axis=(0, 1))
    np.testing.assert_allclose(neutral, 0.3, rtol=0.01)


def test_center_brighter_than_corners():
    c = np.full((H * W, 3), 0.3, np.float32)
    out = _run(c, amount=1.0, hotspot=1.0, warmth=0.0).reshape(H, W, 3)[..., 1]
    center = out[H // 2 - 3: H // 2 + 3, W // 2 - 3: W // 2 + 3].mean()
    corner = out[:4, :4].mean()
    np.testing.assert_allclose(center, 0.3, rtol=0.02)
    np.testing.assert_allclose(corner / center, 0.25, rtol=0.05)  # 1 / (1 + 1)² in the corner
    # smooth and monotonic falloff along the diagonal
    diag = np.array([out[int(t * (H - 1)), int(t * (W - 1))] for t in np.linspace(0.5, 0.0, 11)])
    assert np.all(np.diff(diag) < 0.01)
    assert diag[0] > diag[5] > diag[-1]
    # less hotspot, flatter
    soft = _run(c, amount=1.0, hotspot=0.4, warmth=0.0).reshape(H, W, 3)[..., 1]
    assert soft[:4, :4].mean() > corner + 0.05


def test_screen_texture_is_fine_and_keeps_the_mean():
    lab = reg.LAB["projector"]
    c = np.full((H * W, 3), 0.3, np.float32)
    out = _run(c, amount=1.0, hotspot=0.0, warmth=0.0, um_per_px=10.0).reshape(H, W, 3)[..., 1]  # photo: 2 px grain
    k = out / 0.3
    assert abs(k.mean() - 1.0) < 0.005  # mean nearly unchanged
    assert 0.005 < k.std() < 0.03  # fine, faint texture
    # fine: no low-frequency structure, the 16 × 16 px block means vary much less than the pixels
    blocks = k[: H // 16 * 16, : W // 16 * 16].reshape(H // 16, 16, W // 16, 16).mean(axis=(1, 3))
    assert blocks.std() < 0.25 * k.std()
    # pixels larger than the screen grain average it out
    coarse = lab.aging_color(c, {"px": _px()}, _u(amount=1.0, hotspot=0.0, warmth=0.0, um_per_px=200.0))
    assert (coarse[:, 1] / 0.3).std() < 0.2 * k.std()


def test_crop_sets_the_corner():
    c = np.full((H * W, 3), 0.3, np.float32)
    out = _run(c, amount=1.0, hotspot=1.0, warmth=0.0, frame_w=0.5).reshape(H, W, 3)[..., 1]
    # corner of the crop (x = W/4, y = 0) gets a quarter, outside the crop it falls further
    np.testing.assert_allclose(out[0, W // 4] / 0.3, 0.25, rtol=0.06)
    assert out[0, 0] < out[0, W // 4]
