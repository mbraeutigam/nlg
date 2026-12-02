import numpy as np
import pytest

from nlglab.context import Context
from nlglab.pipeline import build, prepare, run
from nlglab.sources import hdr_scene
from nlglab.spectral import illuminant
from nlglab.tone import ALGORITHMS


def render(library, algorithm, strength, dehalo):
    ill = illuminant("D55")
    pipe = build(library, "warm400", "nlg.scan.neutral", overrides={
        "film/grain.strength": 0.0,
        "output/scan.dynamics.algorithm": algorithm,
        "output/scan.dynamics.strength": strength,
        "output/scan.dynamics.dehalo": dehalo,
    })
    ctx = Context(illuminant=ill, illuminant_label="D55")
    prepare(pipe, ctx)
    out = run(pipe, hdr_scene.scene(ill), ctx)
    return out @ np.array([0.2126, 0.7152, 0.0722])


@pytest.mark.parametrize("algorithm", [a for a in ALGORITHMS if a not in ("none", "reinhard")])
def test_dehalo_removes_halos(library, algorithm):
    without = hdr_scene.halo_overshoot(render(library, algorithm, 1.0, 0.0))
    with_ = hdr_scene.halo_overshoot(render(library, algorithm, 1.0, 1.0))
    if algorithm == "dodge":  # analog contrast mask: fringes are part of the method, de-halo reduces them clearly
        assert with_ <= 0.3 * without
    else:
        assert with_ < 1.0, f"{algorithm}: halo {with_:.2f} L* with de-halo (without: {without:.2f})"


def test_dynamics_compresses_window(library):
    plain = render(library, "none", 0.0, 1.0)
    fused = render(library, "exposure-fusion", 1.0, 1.0)
    win = hdr_scene.WINDOW
    # window gets darker (detail in the highlights), wall stays the same or gets brighter
    assert fused[win].mean() < plain[win].mean()
    assert fused[10:40, 10:100].mean() >= plain[10:40, 10:100].mean() * 0.98
