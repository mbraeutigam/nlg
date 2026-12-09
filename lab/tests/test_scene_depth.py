"""Depth map of the scene for the modules (nlglab.scene_depth, read name scene.depth, depth_when)."""

import numpy as np
import pytest

from nlglab import scene_depth
from nlglab.gen import modules as reg


def test_parity_depth_rises_from_the_top_edge():
    d = scene_depth.parity_depth(0.8)
    rows, cols = scene_depth.PARITY_DEPTH_SHAPE
    assert d.shape == (rows, cols)
    assert np.allclose(d[:, 0], (np.arange(rows) + 0.5) / rows * 0.8)
    assert np.all(d == d[:, :1])


def test_sample_is_bilinear_with_clamp_to_edge():
    d = np.array([[0.0, 1.0], [0.5, 0.5]], np.float32)
    p = np.array([[0.25, 0.25], [0.5, 0.25], [0.0, 0.0], [1.0, 1.0], [0.5, 0.5]])
    v = scene_depth.sample(d, p)
    assert np.allclose(v, [0.0, 0.5, 0.0, 0.5, 0.5])


def test_as_depth_quantizes_to_float16():
    d = scene_depth.as_depth(np.full((2, 2), 0.1234567, np.float32))
    assert d.dtype == np.float32
    assert np.all(d == np.float32(np.float16(0.1234567)))
    assert scene_depth.as_depth(None) is None
    with pytest.raises(ValueError):
        scene_depth.as_depth(np.zeros(3))


def test_haze_reads_the_depth_and_names_its_control():
    m = next(m for m in reg_modules() if m.id == "haze")
    assert "scene.depth" in m.reads
    assert m.depth_when == "density"


def reg_modules():
    from nlglab.modules_schema import load_modules
    from pathlib import Path
    return load_modules(Path(__file__).resolve().parents[2] / "modules")
