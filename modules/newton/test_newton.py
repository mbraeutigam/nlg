"""Lab test of Newton's rings (modules/newton/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

H, W = 200, 300
UM = 36000.0 / W


def _px():
    yy, xx = np.mgrid[0:H, 0:W]
    return np.stack([xx.ravel() + 0.5, yy.ravel() + 0.5], axis=1)


def _u(**over):
    u = {"amount": 0.0, "count": 2.0, "size_mm": 6.0, "seed": 0.0, "um_per_px": UM, "width": W, "height": H}
    u.update(over)
    return u


def test_off_is_identity():
    lab = reg.LAB["newton"]
    c = np.full((H * W, 3), 0.3, np.float32)
    ctx = {"px": _px()}
    assert lab.aging_color(c, ctx, _u()) is c
    assert np.array_equal(reg.apply_hook("aging.color", c, ctx, {"um_per_px": UM, "width": W, "height": H}), c)


def test_patches_from_the_lcg():
    lab = reg.LAB["newton"]
    a, b = lab.patches(7, 6.0), lab.patches(7, 6.0)
    assert np.array_equal(a, b)
    assert not np.allclose(a[:, :2], lab.patches(8, 6.0)[:, :2])
    assert np.all(np.abs(a[:, :2]) <= 0.75)
    assert np.all((a[:, 2] >= 3600.0) & (a[:, 2] <= 6000.0))
    # first LCG step by hand: start 12345, then st · 1664525 + 1013904223 mod 2³²
    st = (12345 * 1664525 + 1013904223) % 2**32
    assert lab.patches(0, 6.0)[0, 0] == 0.75 * (2.0 * (st >> 8) / 2**24 - 1.0)


def test_rings_around_the_contact_point():
    lab = reg.LAB["newton"]
    rp, k = 6000.0, 12.0 * 0.55 / (2.0 * 6000.0**2)
    pts = np.array([[0.0, 0.0, rp, k]])
    r = np.linspace(0.0, 1.2 * rp, 4001)
    q = np.stack([r, np.zeros_like(r)], axis=1)
    g = lab.ring_factor(q, np.array([18000.0, 12000.0]), 0.8, 1, pts)
    np.testing.assert_allclose(g[0], 1.8)  # contact point: bright in transmission (t = 0)
    assert np.all(g[r >= rp] == 1.0)  # outside the patch: unchanged
    # first dark ring at t = λ/4: r = sqrt(λ / (4k)); red larger than green larger than blue
    first = []
    for ch, lam in enumerate((0.610, 0.550, 0.465)):
        r_dark = np.sqrt(lam / (4.0 * k))
        near = np.abs(r - r_dark) < 0.3 * r_dark
        first.append(r[near][np.argmin(g[near, ch])])
        np.testing.assert_allclose(first[-1], r_dark, rtol=0.02)
    assert first[0] > first[1] > first[2]
    # visibility fades toward the edge of the patch
    np.testing.assert_allclose(g[(r > 0.97 * rp) & (r < rp)], 1.0, atol=0.01)
    # and with the ring order m = 2t / 0.55 µm (patch so large that its edge does not act)
    big = np.array([[0.0, 0.0, 1e7, k]])
    rr = np.linspace(0.0, rp, 20001)
    gg = lab.ring_factor(np.stack([rr, np.zeros_like(rr)], axis=1), np.array([18000.0, 12000.0]), 0.8, 1, big)[:, 1]
    m = 2.0 * rr * rr * k / 0.55
    low, high = gg[m < 1.0], gg[(m > 11.0) & (m < 12.0)]
    swing = (high.max() - high.min()) / (low.max() - low.min())
    np.testing.assert_allclose(swing, np.exp(-11.0 / 6.0), rtol=0.1)


def test_rings_appear_in_the_image_without_shifting_the_mean():
    lab = reg.LAB["newton"]
    c = np.full((H * W, 3), 0.3, np.float32)
    out = lab.aging_color(c, {"px": _px()}, _u(amount=1.0, count=4.0, size_mm=8.0, seed=3.0))
    changed = np.abs(out - c).max(axis=1) > 0.01
    assert changed.mean() > 0.05
    assert abs(out.mean() / 0.3 - 1.0) < 0.03
    # colored: the channels differ in the rings
    assert np.abs(out[:, 0] - out[:, 2]).max() > 0.05
    # more patches, more rings
    two = lab.aging_color(c, {"px": _px()}, _u(amount=1.0, count=1.0, size_mm=8.0, seed=3.0))
    assert (np.abs(two - c).max(axis=1) > 0.01).sum() < changed.sum()
