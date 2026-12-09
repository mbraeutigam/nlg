"""keep_light (lab/nlglab/scene_sample.py, film_common.glsl): earlier changes of the light kept when a module moves the
scene, never negative next to bright lamps whose earlier light is softer than the scene."""

import numpy as np

from nlglab.gen import modules as reg
from nlglab.scene_sample import keep_light


def test_difference_where_nothing_was_softened():
    g = np.array([[0.3, 2.0, 5.0]])
    s = np.array([[1.0, 1.0, 1.0]])
    np.testing.assert_allclose(keep_light(s, g, s), g)  # no earlier change: the moved scene
    np.testing.assert_allclose(keep_light(s + 0.5, g, s), g + 0.5)  # earlier light brighter (glow): difference


def test_never_negative_at_a_softened_lamp():
    # lamp: scene 60, bloom took 10 % (54), the moved scene at the edge is dark (2): difference would be −4
    out = keep_light(np.array([54.0]), np.array([2.0]), np.array([60.0]))
    np.testing.assert_allclose(out, 2.0 * 54.0 / 60.0)
    # moved scene brighter than the scene at the point: the difference (the earlier glow moves along)
    np.testing.assert_allclose(keep_light(np.array([54.0]), np.array([70.0]), np.array([60.0])), 64.0)
    # moved scene darker: the loss of the earlier light as a ratio (27), not as the full difference (24)
    np.testing.assert_allclose(keep_light(np.array([54.0]), np.array([30.0]), np.array([60.0])), 27.0)


def test_black_or_negative_scene_keeps_the_difference():
    out = keep_light(np.array([-0.2, 0.1]), np.array([0.05, 0.3]), np.array([-0.1, 0.0]))
    np.testing.assert_allclose(out, [-0.2 + 0.05 + 0.1, 0.1 + 0.3])


def test_zoom_burst_next_to_a_bloomed_lamp_stays_positive():
    lab = reg.LAB["zoom_burst"]
    w, h = 120, 80
    yy, xx = np.mgrid[0:h, 0:w]
    px = np.stack([xx + 0.5, yy + 0.5], axis=-1)
    p = px / [w, h]
    scene = np.full((h, w, 3), 0.05)
    scene[30:50, 80:100] = 60.0  # bright lamp off the zoom center
    soft = scene * 0.7  # earlier light: bloom took 30 % from the lamp ...
    soft[25:55, 75:105] += 3.0  # ... and spread it around
    u = {"amount": 0.3, "center_x": 0.5, "center_y": 0.5, "width": w, "height": h, "scene": scene}
    out = lab.scene_light(soft, {"p": p, "px": px}, u)
    # the plain difference soft + g − scene would go below zero at the inner edge of the lamp
    assert out.min() >= 0.0
