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


# --- kind 1 to 3: watercolour paper, Japanese paper, canvas -----------------------------------------------------

def _apply(c, kind, size=80.0, amount=1.0, um=UM):
    return reg.LAB["paper_texture"].aging_color(c, {"px": _px()}, {"amount": amount, "size_um": size, "kind": kind,
                                                                     "um_per_px": um})


def test_kind_zero_is_the_photo_paper():
    c = np.full((H * W, 3), 0.3, np.float32)
    lab = reg.LAB["paper_texture"]
    a = lab.aging_color(c, {"px": _px()}, {"amount": 0.8, "size_um": 80.0, "um_per_px": UM})
    assert np.array_equal(a, _apply(c, 0.0, amount=0.8))


def test_fibre_mean():
    um = (np.random.default_rng(0).random((200000, 2)) * 1e5).astype(np.float32)
    lab = reg.LAB["paper_texture"]
    for s in (80.0, 400.0):
        assert abs(float(lab.fibres(um, s).mean()) - lab.FIBRE_MEAN) < 0.005


def test_each_kind_changes_a_192_px_image_and_keeps_the_mean():
    lab = reg.LAB["paper_texture"]
    c = np.full((H * W, 3), 0.3, np.float32)
    base = _apply(c, 0.0, size=900.0)
    for kind in (1.0, 2.0, 3.0):
        out = _apply(c, kind, size=900.0)  # about 11 px per feature at the parity chart scale (79 µm per pixel)
        assert np.abs(out - base).mean() > 2e-3, kind
        st = lab.factor_stats(out, c, H, W)
        assert st["sd"] > 0.01 and abs(st["mean"] - 1.0) <= 0.1 * st["sd"], (kind, st)


def test_watercolour_ink_collects_in_the_hollows():
    lab = reg.LAB["paper_texture"]
    um = _px() * np.float32(UM)
    h = lab.height(um, np.float32(900.0), 1)
    dark = _apply(np.full((H * W, 3), 0.05, np.float32), 1.0, size=900.0)[:, 1]
    white = _apply(np.ones((H * W, 3), np.float32), 1.0, size=900.0)[:, 1]
    ink = np.log(dark / 0.05) - np.log(white)  # change of the ink alone, without the relief
    assert np.corrcoef(ink, h)[0, 1] > 0.95  # darker where h is low
    assert ink.min() < -0.1 and ink.max() > 0.1


def test_japanese_paper_has_long_fibres_in_several_directions():
    lab = reg.LAB["paper_texture"]
    yy, xx = np.mgrid[0:400, 0:400]
    um = np.stack([xx.ravel(), yy.ravel()], 1).astype(np.float32) * np.float32(10.0)
    f = lab.fibres(um, 80.0).reshape(400, 400)
    assert 0.1 < f.mean() < 0.3 and (f > 0.9).mean() > 0.05
    # along a fibre (direction 0.3 rad) the cover stays correlated far longer than across it
    d = f - f.mean()

    def corr(dx, dy):  # autocorrelation of the cover at the offset (dx, dy) in pixels
        a = d[max(0, -dy):400 - max(0, dy), max(0, -dx):400 - max(0, dx)]
        b = d[max(0, dy):400 + min(0, dy), max(0, dx):400 + min(0, dx)]
        return float((a * b).mean() / d.var())
    assert corr(19, 6) > corr(-6, 19) + 0.1


def test_canvas_is_a_regular_weave():
    lab = reg.LAB["paper_texture"]
    yy, xx = np.mgrid[0:200, 0:200]
    um = np.stack([xx.ravel() + 0.5, yy.ravel() + 0.5], 1).astype(np.float32) * np.float32(10.0)
    h = lab.weave(um, 80.0).reshape(200, 200)  # 8 px per thread
    period = np.abs(h[:, 16:] - h[:, :-16]).mean()  # two threads: the same over/under state
    half = np.abs(h[:, 8:] - h[:, :-8]).mean()  # one thread: the other thread on top
    assert period < 0.3 * half


def test_new_kinds_statistics_match_in_float64():
    """Like test_statistics_match_engine_formula: the float64 formula (other sine-hash values, like the GPU) gives the
    same statistics of the factor for the new kinds (tolerance as in the coarse parity case)."""
    lab = reg.LAB["paper_texture"]
    px = _px()
    c = np.full((len(px), 3), 0.3, np.float32)
    for kind, size in ((1, 900.0), (2, 300.0), (3, 900.0)):  # fibres: smaller, so that the chart holds many
        out = _apply(c, float(kind), size=size)
        st32 = lab.factor_stats(out, c, H, W)
        um = px.astype(np.float64) * UM
        h0 = lab.height(um, size, kind, np.float64)
        h1 = lab.height(um - 0.3 * size, size, kind, np.float64)
        if kind == 1:
            f = 0.3 ** (0.4 * (0.5 - h0)) * (1 + 0.18 * (h0 - h1))
        elif kind == 2:
            f = (1 + 0.12 * (h0 - h1)) * (1 + 0.15 * (h0 - lab.FIBRE_MEAN))
        else:
            f = 1 + 0.3 * (h0 - h1)
        st64 = lab.factor_stats(np.repeat(f[:, None], 3, 1) * 0.3, c, H, W)
        assert lab.stats_mismatch(st64, st32, 0.1, 0.08) == [], (kind, st64, st32)
