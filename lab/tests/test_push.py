import numpy as np
import pytest

from nlglab.pipeline import build


def develop(library, film, push):
    pipe = build(library, film, overrides={"film/develop.pushPull": push})
    dev = next(p for p in pipe.plugins if p.short == "develop")
    dev.prepare(None)
    return dev


@pytest.mark.parametrize("film", ["warm800", "warm400", "bwneutral400"])
def test_push_raises_density_and_contrast(library, film):
    h = 10.0 ** np.linspace(-3.0, 0.0, 31)
    data = np.repeat(h[:, None], 3, axis=1)
    normal = develop(library, film, 0.0).apply(data, None)
    pushed = develop(library, film, 1.0).apply(data, None)
    mid = slice(10, 25)
    assert np.all(pushed[mid] > normal[mid])
    assert np.all(np.ptp(pushed[mid], axis=0) > np.ptp(normal[mid], axis=0))


def test_push_table_interpolates(library):
    dev = develop(library, "warm800", 0.0)
    s0, g0, _ = dev.push_values(1.0)
    s1, g1, _ = dev.push_values(2.0)
    sm, gm, _ = dev.push_values(1.5)
    assert np.allclose(sm, (s0 + s1) / 2) and np.allclose(gm, (g0 + g1) / 2)
    # Measured values Warm 800 (EI 1600): real speed gain clearly below one stop (0.3 log H)
    assert 0.05 < s0.mean() < 0.2 and 1.1 < g0.mean() < 1.3


def test_push_recovers_underexposure(render_gray):
    under = render_gray("D55", -1.0, film="warm800")
    pushed = render_gray("D55", -1.0, film="warm800", overrides={"film/develop.pushPull": 1})
    normal = render_gray("D55", 0.0, film="warm800")
    assert under[1] < pushed[1]
    assert pushed[1] < normal[1] * 1.15


def test_reversal_push_brightens(library):
    h = 10.0 ** np.linspace(-3.0, 0.0, 31)
    data = np.repeat(h[:, None], 3, axis=1)
    normal = develop(library, "bright100", 0.0).apply(data, None)
    pushed = develop(library, "bright100", 1.0).apply(data, None)
    assert np.all(pushed[10:25] < normal[10:25])  # slide: less density = brighter
