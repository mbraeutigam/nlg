"""Lab test of the long exposure (modules/stack/lab.py, via the generated registry nlglab.gen.modules)."""

import numpy as np
import pytest

from nlglab.gen import modules as reg

H, W = 8, 10
RNG = np.random.default_rng(3)
SCENE = RNG.uniform(0.0, 1.0, (H, W, 3))


def _u(stack=None) -> dict:
    return {"manifest": {} if stack is None else {"stack": stack}}


def test_registered_at_scene_frames():
    assert ("stack", reg.LAB["stack"].scene_frames) in reg.LAB_ONLY_HOOKS["scene.frames"]
    assert reg.LAB_HOOK_INPUTS["scene.frames"] == "frames"
    assert reg.PLUGIN_CLASSES["nlg.op.stack"] is reg.LAB["stack"].Stack


def test_without_manifest_entry_is_identity():
    lab = reg.LAB["stack"]
    assert lab.scene_frames(SCENE, {"frames": [SCENE]}, _u()) is SCENE


def test_mean_of_frames():
    lab = reg.LAB["stack"]
    other = RNG.uniform(0.0, 1.0, (H, W, 3))
    out = lab.scene_frames(SCENE, {"frames": [other]}, _u({"durationS": 2.0, "handheld": False}))
    assert np.array_equal(out, (SCENE + other) / 2)


def test_missing_frames_rejected():
    lab = reg.LAB["stack"]
    with pytest.raises(ValueError, match="frames="):
        lab.scene_frames(SCENE, {"frames": None}, _u({"durationS": 2.0, "handheld": False}))


def test_shift_to_aligns_integer_shift():
    lab = reg.LAB["stack"]
    moved = np.roll(SCENE, 2, axis=1)
    back = lab.shift_to(SCENE, moved)
    assert np.allclose(back[:, 3:-3], SCENE[:, 3:-3])


def test_bake_exact_writes_manifest():
    lab = reg.LAB["stack"]
    plugin = lab.PLUGIN({"durationS": 30.0, "handheld": True}, ".")
    m = {}
    lab.bake_exact(plugin, None, m, None)
    assert m == {"stack": {"durationS": 30.0, "handheld": True}}
