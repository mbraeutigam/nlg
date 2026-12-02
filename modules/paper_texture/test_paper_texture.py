"""Lab test of the paper texture (modules/paper_texture/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

H, W = 306, 454  # color chart of the parity cases
UM = 36000.0 / W  # 35 mm: long side 36 mm
# Parity cases of the module (module.yaml parity.cases): size (µm), limit of the standard deviation (relative), limit
# of the autocorrelation
CASES = {n: (c["settings"]["paper_texture.size_um"], c["stats"]["tolerance"], c["stats"]["ac_tolerance"])
         for n, c in reg.PARITY_CASES.items() if c["module"] == "paper_texture"}


def _px() -> np.ndarray:
    y, x = np.mgrid[0:H, 0:W]
    return np.stack([x.ravel() + 0.5, y.ravel() + 0.5], axis=1).astype(np.float32)


def test_off_is_identity():
    lab = reg.LAB["paper_texture"]
    c = np.array([[0.01, 0.02, 0.03], [0.3, 0.2, 0.1]], np.float32)
    ctx = {"px": np.zeros((2, 2), np.float32)}
    assert lab.aging_color(c, ctx, {"amount": 0.0, "size_um": 80.0, "um_per_px": UM}) is c
    assert np.array_equal(reg.apply_hook("aging.color", c, ctx, {"um_per_px": UM}), c)
    assert reg.RETIRED_NAMES["paper_texture"] == ("paper_texture.amount",)
    assert reg.RETIRED_NAMES["texture_um"] == ("paper_texture.size_um",)


def _stats_f64(size_um: float, offset=(-0.3, -0.3)) -> dict:
    """The same formula in float64 (different sine hash per cell, like on the GPU) as an image with base 1."""
    lab = reg.LAB["paper_texture"]
    f = lab.factor(_px().astype(np.float64) * UM, 0.8, size_um, np.float64, offset)
    return lab.factor_stats(np.repeat(f[:, None], 3, axis=1), np.ones((len(f), 3)), H, W)


def test_statistics_match_engine_formula():
    """Lab (float32) against the same formula in float64: the sine hash yields different individual values there, like
    on the GPU. Mean, standard deviation and autocorrelation of the factor c'/c must match (stats_mismatch, like
    check_parity_stats). Control checks: wrong size (80 instead of 900 µm) or mirrored direction of the offset fail. A
    fully reversed offset (+0.3, +0.3) gives the same image shifted and negated; no second-order statistic (standard
    deviation, autocorrelation) can detect it."""
    lab = reg.LAB["paper_texture"]
    px = _px()
    c = np.full((len(px), 3), 0.3, np.float32)
    for name, (size, tol_sd, tol_ac) in CASES.items():
        out = reg.apply_hook("aging.color", c, {"px": px},
                             {"paper_texture.amount": 0.8, "paper_texture.size_um": size, "um_per_px": UM})
        f32 = (out / c)[:, 1].astype(np.float64)
        f64 = lab.factor(px.astype(np.float64) * UM, 0.8, size, np.float64)
        assert not np.allclose(f32, f64, atol=1e-3), name  # individual values differ
        st_lab = lab.factor_stats(out, c, H, W)
        st_eng = _stats_f64(size)
        assert st_lab["sd"] > 5e-3, name  # visible effect
        assert lab.stats_mismatch(st_eng, st_lab, tol_sd, tol_ac) == [], (name, st_eng, st_lab)
        if name == "paper_texture_coarse":
            assert st_lab["ac"][0] > 0.8  # structure over several pixels
            # Control checks: wrong size on one side, mirrored direction of the relief
            assert "Autocorrelation 0" in lab.stats_mismatch(_stats_f64(80.0), st_lab, tol_sd, tol_ac)
            assert "Autocorrelation 2" in lab.stats_mismatch(_stats_f64(size, (-0.3, 0.3)), st_lab, tol_sd, tol_ac)
