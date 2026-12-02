"""Lab test of the color crossover (modules/crossover/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

W, H = 8, 4
OFFSET = -0.5  # log10 h_white + EV · log10 2


def _ctx(stops: float):
    # Exposure of stops stops above or below middle gray, the same in all layers
    log_h = np.full((H, W, 3), OFFSET + np.log10(0.18) + stops * np.log10(2.0), np.float32)
    yy, xx = np.mgrid[0:H, 0:W]
    return {"log_h": log_h, "px": np.stack([xx + 0.5, yy + 0.5], axis=-1)}


def _s(kind="scan", **over):
    s = {"manifest": {"output": {"kind": kind}}, "exposure_offset": OFFSET, "width": W, "height": H}
    s.update(over)
    return s


def test_off_is_identity():
    lab = reg.LAB["crossover"]
    dens = np.full((H, W, 3), 0.8, np.float32)
    ctx = _ctx(0.0)
    u = {"shadow_hue": 120.0, "shadow": 0.0, "high_hue": 300.0, "high": 0.0, "exposure_offset": OFFSET,
         "manifest": {"output": {"kind": "scan"}}}
    assert lab.negative_density(dens, ctx, u) is dens
    # black-and-white paper: no color layers, off
    assert lab.negative_density(dens, ctx, dict(u, shadow=1.0, manifest={"output": {"kind": "paper"}})) is dens
    # via the dispatcher with defaults (strengths 0); old names only in RETIRED_NAMES
    assert np.array_equal(reg.apply_hook("negative.density", dens, ctx, _s()), dens)
    assert reg.RETIRED_NAMES["cross_shadow"] == ("crossover.shadow",)


def test_shadows_shift_toward_hue():
    # Shadows (−3 stops and less) get the full offset of the shadows, highlights (+3) that of the highlights. Hue
    # 120° (green): more density in the green layer (negative: more green in the positive), less in red and blue.
    dens = np.full((H, W, 3), 0.8, np.float32)
    s = _s(**{"crossover.shadow": 1.0, "crossover.shadow_hue": 120.0, "crossover.high": 0.0})
    dark = reg.apply_hook("negative.density", dens, _ctx(-4.0), s)
    d = dark[0, 0] - 0.8
    assert d[1] > 1e-2 and d[0] < -1e-2 and d[2] < -1e-2
    np.testing.assert_allclose(dark[0, 0], 0.8 + reg.LAB["crossover"].offsets(120.0, 1.0, 1.0), atol=1e-6)
    np.testing.assert_allclose(reg.apply_hook("negative.density", dens, _ctx(4.0), s), dens, atol=1e-6)
    mid = reg.apply_hook("negative.density", dens, _ctx(0.0), s)
    np.testing.assert_allclose(mid[0, 0] - 0.8, 0.5 * d, atol=1e-6)  # middle gray: half
    # slide: reversed sign
    slide = reg.apply_hook("negative.density", dens, _ctx(-4.0), dict(s, manifest={"output": {"kind": "projection"}}))
    np.testing.assert_allclose(slide[0, 0] - 0.8, -d, atol=1e-6)
