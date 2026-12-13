"""Lab test of the glass lantern slide (modules/lantern_slide/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

W, H = 360, 240  # short side 240 px = 82.55 mm: 2.907 px per mm
MM = H / 82.55


def _run(w=W, h=H, **u):
    yy, xx = np.mgrid[0:h, 0:w]
    px = np.stack([xx.ravel() + 0.5, yy.ravel() + 0.5], axis=-1)
    u = dict({"amount": 1.0, "mask_mm": 10.0, "corner": 0.0, "tape_mm": 5.0, "um_per_px": 100.0, "width": w,
              "height": h}, **u)
    return reg.LAB["lantern_slide"].aging_color(np.full((w * h, 3), 0.3), {"px": px}, u).reshape(h, w, 3)[..., 1]


def test_off_is_identity():
    c = np.full((4, 3), 0.3)
    u = {"amount": 0.0, "mask_mm": 9.0, "corner": 0.15, "tape_mm": 5.0, "um_per_px": 100.0, "width": 2, "height": 2}
    assert reg.LAB["lantern_slide"].aging_color(c, {"px": np.zeros((4, 2))}, u) is c
    assert np.array_equal(reg.apply_hook("aging.color", c, {"px": np.zeros((4, 2))}, {}), c)


def test_tape_mask_and_image_from_the_edge_inwards():
    row = _run()[H // 2]
    tape, mask = int(5 * MM), int(10 * MM)
    assert np.all((row[:tape - 2] > 0.02) & (row[:tape - 2] < 0.05))  # binding tape with fibres
    assert np.ptp(_run(4 * W, 4 * H)[2 * H, :4 * tape - 4]) > 3e-3  # fibres show once a pixel is fine enough
    np.testing.assert_allclose(row[tape + 3:mask - 1], 0.012, atol=1e-9)  # black paper
    np.testing.assert_allclose(row[mask + 2:W - mask - 2], 0.3, atol=1e-9)  # image untouched
    assert row[-3] < 0.05


def test_same_slide_in_portrait_and_at_another_size():
    # mask width in pixels follows the short side only: same in both orientations, twice as wide at twice the size
    def opening(o):
        return (o[o.shape[0] // 2] > 0.2).sum(), (o[:, o.shape[1] // 2] > 0.2).sum()

    land, port, big = opening(_run()), opening(_run(H, W)), opening(_run(2 * W, 2 * H))
    assert land == port[::-1]
    assert abs(big[0] - 2 * land[0]) <= 2 and abs(big[1] - 2 * land[1]) <= 2


def test_corner_one_is_a_circle_on_a_square_slide():
    o = _run(H, H, corner=1.0) > 0.2
    r = H / 2 - 10 * MM
    assert abs(o.sum() / (np.pi * r * r) - 1.0) < 0.02
    assert _run(H, H, corner=0.0)[int(12 * MM), int(12 * MM)] > 0.2 and not o[int(12 * MM), int(12 * MM)]


def test_crop_and_amount():
    o = _run(frame_w=0.8)[H // 2]
    # mask measured from the edge of the crop
    np.testing.assert_allclose(o[36 + int(6 * MM) + 1:36 + int(10 * MM) - 1], 0.012, atol=1e-9)
    half = _run(amount=0.5)[H // 2, int(7.5 * MM)]
    np.testing.assert_allclose(half, 0.5 * (0.3 + 0.012), atol=1e-9)
