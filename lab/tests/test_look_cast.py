"""Light cast in the scanLook (scan.look_cast_delta, 2026-11-20): do not amplify cool casts, warm ones as before."""
import numpy as np

from nlglab.plugins.scan import CAST_LUMA, look_cast_delta

E = 1.79 * np.eye(3) + (1 - 1.79) * np.outer(np.ones(3), [0.25, 0.5, 0.25])  # saturation like Saturated


def test_cool_cast_is_reduced_to_keep():
    cast = np.array([-0.08, 0.0, 0.10])  # blue over red: cool light
    d = look_cast_delta(cast, E, 1.27)
    c = cast - np.array([0.25, 0.5, 0.25]) @ cast
    shown = 1.27 * (E @ c) + d  # cast after the look plus offset
    assert abs(CAST_LUMA @ d) < 1e-12  # brightness stays
    assert np.ptp(shown - c) < 1e-9  # up to a neutral shift exactly the cast without amplification


def test_warm_and_neutral_cast_unchanged():
    assert np.all(look_cast_delta(np.array([0.10, 0.0, -0.12]), E, 1.27) == 0)
    assert np.all(look_cast_delta(np.zeros(3), E, 1.27) == 0)
