"""Lab test of split toning (modules/split_tone/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np

from nlglab.gen import modules as reg

LUMA = np.array([0.2126, 0.7152, 0.0722], np.float32)
ON = {"split_tone.shadow_hue": 220.0, "split_tone.shadow": 0.8, "split_tone.high_hue": 45.0, "split_tone.high": 0.6,
      "split_tone.balance": 0.5}


def _grey(y) -> np.ndarray:
    return np.repeat(np.asarray(y, np.float32)[:, None], 3, axis=1)


def _ctx(n: int) -> dict:
    return {"px": np.zeros((n, 2), np.float32)}


def test_off_is_identity():
    lab = reg.LAB["split_tone"]
    c = _grey([0.01, 0.18, 0.7])
    u = {"shadow_hue": 220.0, "shadow": 0.0, "high_hue": 45.0, "high": 0.0, "balance": 0.0}
    assert lab.print_color(c, _ctx(len(c)), u) is c
    assert np.array_equal(reg.apply_hook("print.color", c, _ctx(len(c)), {}), c)
    assert reg.RETIRED_NAMES["split_shadow"] == ("split_tone.shadow",)


def test_luminance_kept():
    c = _grey([0.0, 0.01, 0.05, 0.18, 0.5, 0.8, 1.0])
    for balance in (0.5, -2.5, 2.5):
        out = reg.apply_hook("print.color", c, _ctx(len(c)), dict(ON, **{"split_tone.balance": balance}))
        np.testing.assert_allclose(out @ LUMA, c @ LUMA, rtol=1e-5, atol=1e-7)  # brightness stays
        np.testing.assert_array_equal(out[0], c[0])  # black stays
        np.testing.assert_array_equal(out[-1], c[-1])  # white stays
        # shadows blue (220°), highlights yellow (45°); balance ±2.5: fully the color of the highlights or shadows
        if balance != 2.5:
            assert out[1, 2] > out[1, 0] + 1e-3
        else:
            assert out[1, 0] > out[1, 2] + 1e-3
        if balance != -2.5:
            assert out[5, 0] > out[5, 2] + 1e-3
