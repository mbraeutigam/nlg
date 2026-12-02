import numpy as np
import pytest

from nlglab import LAB_ROOT
from nlglab.context import Context, VirtualCamera
from nlglab.pipeline import build, prepare, run
from nlglab.presets import PresetLibrary
from nlglab.sources import chart
from nlglab.spectral import illuminant


@pytest.fixture(scope="session")
def library():
    return PresetLibrary(LAB_ROOT)


@pytest.fixture
def render_gray(library):
    """Renders a gray surface (reflectance r) under an illuminant, result: linear sRGB (3,)."""

    def _render(light="D55", ev=0.0, reflectance=0.18, film="warm400", overrides=None):
        ill = illuminant(light)
        pipe = build(library, film, overrides=overrides)
        ctx = Context(illuminant=ill, illuminant_label=str(light), camera=VirtualCamera(exposure_comp_ev=ev))
        prepare(pipe, ctx)
        out = run(pipe, chart.flat_scene(ill, reflectance, size=4), ctx)
        return out.reshape(-1, 3).mean(axis=0)

    return _render
