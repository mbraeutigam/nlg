"""Lab reference of lateral chromatic aberration, same computation as modules/lateral_ca/stage.glsl (photo).

The computation itself lives in ca.py in the module folder (layer_scenes, formerly nlglab/lateral_ca.py); this
module applies it like the shader to the light after the lens.
"""

from __future__ import annotations

import numpy as np

from nlglab.scene_sample import keep_light

from . import ca

__all__ = ["scene_layers"]


def scene_layers(L: dict, ctx: dict, u: dict) -> dict:
    """L: layer light like LensLight in the shader, dict with xyz (h, w, 3) light after the lens, ca_w (0 = off, layer
    unused) and layer (three fields (h, w, 3), equal to xyz without lateral CA). ctx: p, px, layers (unused; the lab
    always computes all three layers over the whole image).

    u: strength (‰, 0 = off), center (share of the decentered element), type (0 single lens, 1 achromat, 2 apochromat),
    profile (gradient), color_inner/color_outer (no effect), scene (undisplaced scene (h, w, 3)), manifest
    (exposure.layerWeights: light source × sensitivity per layer, 81 × 3).

    Returns: new dict; layer[l] = xyz + (layer scene − scene). The soft onset (ca_w in the shader per image point) is
    already contained in layer_scenes; ca_w is 1 here as soon as the module computes.
    """
    strength = float(u["strength"])
    if strength == 0.0 or not np.isfinite(strength):  # off (NaN too): like the dispatcher in the shader (mod_lateral_ca[0].x = 0)
        return L
    scene = np.asarray(u["scene"])
    weights = np.asarray(u["manifest"]["exposure"]["layerWeights"], float)
    # clamps like pack_lateral_ca
    t = float(u["type"])
    kind = int(np.clip(np.sign(t) * np.floor(abs(t) + 0.5), 0, 2))  # std::lround: halves round away from 0
    center = float(np.clip(u["center"], 0.0, 1.0))
    profile = float(np.clip(u["profile"], 0.0, 1.0))
    layers = ca.layer_scenes(scene, weights, strength, kind, center, profile)
    xyz = L["xyz"]
    return {"xyz": xyz, "ca_w": 1.0, "layer": [keep_light(xyz, lay, scene) for lay in layers]}
