"""Lab test of the film scanner (modules/scanner/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

H, W = 200, 300
UM = 36000.0 / W  # 35 mm film: long side 36 mm


def _px(h=H, w=W):
    yy, xx = np.mgrid[0:h, 0:w]
    return np.stack([xx.ravel() + 0.5, yy.ravel() + 0.5], axis=1)


def _u(**over):
    u = {"amount": 0.0, "streaks": 0.5, "shadow_noise": 0.5, "um_per_px": UM, "width": W, "height": H}
    u.update(over)
    return u


def _run(c, **over):
    return reg.LAB["scanner"].aging_color(c, {"px": _px()}, _u(**over))


def test_off_is_identity():
    c = np.full((H * W, 3), 0.3, np.float32)
    assert _run(c) is c
    assert _run(c, streaks=1.0, shadow_noise=1.0) is c  # only amount switches on
    assert np.array_equal(reg.apply_hook("aging.color", c, {"px": _px()}, {"um_per_px": UM, "width": W, "height": H}), c)


def test_hash_is_lowbias32_of_the_grain():
    from nlg_modules.grain import cells

    x = np.random.default_rng(3).integers(0, 2**32, 1000, dtype=np.uint64).astype(np.uint32)
    assert np.array_equal(reg.LAB["scanner"]._hash(x), cells.hash32(x))


def test_streaks_run_along_the_long_side():
    c = np.full((H * W, 3), 0.3, np.float32)
    k = (_run(c, amount=1.0, streaks=1.0, shadow_noise=0.0).reshape(H, W, 3) / 0.3)[..., 1]
    # landscape frame: scan direction horizontal, every row constant, rows differ
    assert np.abs(k - k[:, :1]).max() < 1e-6
    rows = k[:, 0]
    assert 0.005 < rows.std() < 0.03  # faint
    assert np.abs(np.diff(rows)).mean() > 0.005  # fine lines from cell to cell
    assert abs(rows.mean() - 1.0) < 0.01
    # portrait frame: scan direction vertical, every column constant
    lab = reg.LAB["scanner"]
    kp = lab.aging_color(np.full((W * H, 3), 0.3), {"px": _px(W, H)},
                         _u(amount=1.0, streaks=1.0, shadow_noise=0.0, width=H, height=W)).reshape(W, H, 3)[..., 1]
    assert np.abs(kp - kp[:1]).max() < 1e-6 and kp[0].std() > 0.003
    # a crop that turns the frame upright turns the scan direction as well
    kc = _run(c, amount=1.0, streaks=1.0, shadow_noise=0.0, frame_w=0.4).reshape(H, W, 3)[..., 1]
    assert np.abs(kc - kc[:1]).max() < 1e-6


def test_shadow_noise_is_larger_in_dark_areas():
    lab = reg.LAB["scanner"]
    out = {}
    for level in (0.01, 0.05, 0.5):
        c = np.full((H * W, 3), level)
        o = _run(c, amount=1.0, streaks=0.0, shadow_noise=1.0)
        out[level] = o
        rel = o / level
        assert abs(rel.mean() - 1.0) < 0.01  # mean preserved (log-normal factor with mean 1)
        assert np.all(o > 0.0)  # stays positive
    rel_std = {lv: (o / lv).std() for lv, o in out.items()}
    assert rel_std[0.01] > 3 * rel_std[0.05] > 3 * rel_std[0.5] * 0.9
    np.testing.assert_allclose(rel_std[0.5], 0.005 / 0.5, rtol=0.1)  # constant noise in transmittance
    # visible in the encoded image (log): far more spread in the shadows
    assert np.log(out[0.01]).std() > 5 * np.log(out[0.5]).std()
    # noise is independent per pixel and channel, standard normal
    z = lab.gauss(_px())
    assert abs(z.mean()) < 0.02 and abs(z.std() - 1.0) < 0.02
    assert abs(np.corrcoef(z[:, 0], z[:, 1])[0, 1]) < 0.02
    assert abs(np.corrcoef(z[:-1, 1], z[1:, 1])[0, 1]) < 0.02


def test_noise_is_deterministic():
    c = np.full((H * W, 3), 0.02, np.float32)
    a = _run(c, amount=1.0)
    b = _run(c, amount=1.0)
    assert np.array_equal(a, b)
    assert not np.array_equal(a, c)
