import numpy as np
import pytest

from nlglab.context import Context, VirtualCamera
from nlglab.pipeline import build, prepare
from nlglab.spectral import illuminant


def reciprocity(library, film, shutter_s):
    pipe = build(library, film)
    ctx = Context(illuminant=illuminant("D55"), illuminant_label="D55", camera=VirtualCamera(shutter_s=shutter_s))
    prepare(pipe, ctx)
    plugin = next(p for p in pipe.plugins if p.short == "reciprocity")
    return plugin, ctx


def ramp(ctx, stops):
    h_mid = 10.0 ** ctx.film.log10_h_mid
    h = h_mid * 2.0 ** np.asarray(stops, dtype=float)
    return np.repeat(h[:, None], 3, axis=1)


@pytest.mark.parametrize("film", ["bwneutral400", "bwwarm400", "teal100", "green400"])
def test_no_change_at_reference_time(library, film):
    plugin, ctx = reciprocity(library, film, plugin_ref := 0.01)
    plugin.values["referenceTimeS"] = plugin_ref
    data = ramp(ctx, np.linspace(-6, 4, 21))
    assert np.allclose(plugin.apply(data, ctx), data)


def test_bwneutral400_long_exposure_follows_table(library):
    """Own table (tools/build_film.py): one stop of correction at 10 s; this makes the gray card look correctly
    exposed again."""
    plugin, ctx = reciprocity(library, "bwneutral400", 10.0)
    corrected = ramp(ctx, [1.0])
    effective = plugin.apply(corrected, ctx)[0, 1]
    assert np.log2(effective / 10.0 ** ctx.film.log10_h_mid) == pytest.approx(0.0, abs=0.05)
    # without correction more than one stop is missing (lower illuminance, larger error)
    plain = ramp(ctx, [0.0])
    assert -np.log2(plugin.apply(plain, ctx)[0, 1] / plain[0, 1]) > 1.0


def test_long_exposure_raises_contrast(library):
    plugin, ctx = reciprocity(library, "bwneutral400", 10.0)
    data = ramp(ctx, [-4.0, 0.0, 3.0])
    out = plugin.apply(data, ctx)
    loss = -np.log2(out[:, 1] / data[:, 1])
    assert loss[0] > loss[1] > loss[2]  # shadows lose the most


def test_slide_color_shift_follows_table(library):
    """Own table: blue loses slightly more than red and green in a long exposure (image gets warmer)."""
    plugin, ctx = reciprocity(library, "teal100", 32.0)
    out = plugin.apply(ramp(ctx, [0.0]), ctx)[0]
    assert out[2] < out[1] and out[2] < out[0]


def test_cine_films_have_no_plugin(library):
    pipe = build(library, "cinemaday200")
    assert not any(p.short == "reciprocity" for p in pipe.plugins)
