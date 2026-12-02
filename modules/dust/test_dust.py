"""Lab test of dust and scratches (modules/dust/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

H, W = 306, 454  # color chart of the parity cases
UM = 36000.0 / W  # 35 mm film: long side 36 mm
ON = {"dust.amount": 1.0, "dust.size_um": 300.0, "dust.scratches": 1.0, "um_per_px": UM}


def _px() -> np.ndarray:
    y, x = np.mgrid[0:H, 0:W]
    return np.stack([x.ravel() + 0.5, y.ravel() + 0.5], axis=1).astype(np.float32)


def test_off_is_identity():
    lab = reg.LAB["dust"]
    c = np.array([[0.01, 0.02, 0.03], [0.3, 0.2, 0.1]], np.float32)
    ctx = {"px": np.zeros((2, 2), np.float32)}
    assert lab.aging_color(c, ctx, {"amount": 0.0, "size_um": 40.0, "scratches": 0.0, "um_per_px": UM}) is c
    assert np.array_equal(reg.apply_hook("aging.color", c, ctx, {"um_per_px": UM}), c)
    assert reg.RETIRED_NAMES["dust"] == ("dust.amount",)
    assert reg.RETIRED_NAMES["dust_um"] == ("dust.size_um",)
    assert reg.RETIRED_NAMES["scratches"] == ("dust.scratches",)


def test_coverage_matches_engine_formula():
    """Lab (float32) against the same formula in float64: the sine hash yields different individual values there, as on the GPU.
    Covered share (|Δ| > 1 %) at most 20 % apart, fully covered pixels have the color of the dust."""
    lab = reg.LAB["dust"]
    px = _px()
    c = np.full((len(px), 3), 0.3, np.float32)
    for kind, colour in (("scan", 0.95), ("projection", 0.02)):
        out = reg.apply_hook("aging.color", c, {"px": px}, dict(ON, manifest={"output": {"kind": kind}}))
        covered = np.abs(out - c).max(axis=1) > 0.01
        m64 = lab.coverage(px.astype(np.float64) * UM, 1.0, 300.0, 1.0, np.float64)
        share, share64 = covered.mean(), (np.abs(m64 * (colour - 0.3)) > 0.01).mean()
        assert share > 0.01  # visible effect
        assert abs(share - share64) <= 0.2 * share64
        # like check_parity_stats: at least 50 covered pixels in the color of the dust (±0.002)
        full = covered & (np.abs(out - colour).max(axis=1) < 2e-3)
        assert full.sum() >= 50
        assert np.all(np.sign(out[covered] - c[covered]) == np.sign(colour - 0.3))  # toward the color of the dust
