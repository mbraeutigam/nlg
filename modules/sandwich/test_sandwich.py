"""Lab test of the sandwich (modules/sandwich/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np
import pytest

from nlglab.gen import modules as reg

H, W = 4, 5
DENS = np.full((H, W, 3), 0.5, np.float32)
SECOND = np.full((H, W, 3), 0.2)


def _u(second_ev=None) -> dict:
    manifest = {} if second_ev is None else {"sandwich": {"secondEv": second_ev}}
    return {"manifest": manifest, "width": W, "height": H,
            "expose": lambda xyz: np.log10(np.maximum(xyz, 1e-12)).reshape(-1, 3),  # log10 H (N, 3)
            "develop": lambda log_h: 1.0 + log_h}  # density from log10 H, for the test only


def test_registered_at_negative_second():
    assert ("sandwich", reg.LAB["sandwich"].negative_second) in reg.LAB_ONLY_HOOKS["negative.second"]
    assert reg.LAB_HOOK_INPUTS["negative.second"] == "sandwich"


def test_without_manifest_entry_is_identity():
    lab = reg.LAB["sandwich"]
    assert lab.negative_second(DENS, {"sandwich": SECOND}, _u()) is DENS


def test_density_of_second_negative_added():
    lab = reg.LAB["sandwich"]
    out = lab.negative_second(DENS, {"sandwich": SECOND}, _u(1.0))
    log_h = np.float32(np.float16(np.log10(0.2) + np.float32(np.log10(2.0))))  # offset by secondEv, fp16
    assert out.shape == (H, W, 3)
    assert np.allclose(out, DENS + 1.0 + log_h, atol=1e-6)


def test_missing_second_scene_rejected():
    lab = reg.LAB["sandwich"]
    with pytest.raises(ValueError, match="sandwich="):
        lab.negative_second(DENS, {"sandwich": None}, _u(0.0))


def test_bake_exact_writes_manifest():
    lab = reg.LAB["sandwich"]
    plugin = lab.PLUGIN({"secondEv": -1.0}, ".")
    m = {}
    lab.bake_exact(plugin, None, m, None)
    assert m == {"sandwich": {"secondEv": -1.0}}
