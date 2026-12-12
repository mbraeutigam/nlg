"""Lab reference of the three-colour separation (hook exposure.sum), same computation as modules/trichrome/stage.glsl
and pack_trichrome (modules/trichrome/engine.cpp).

The frame sequence of the burst is the input render(exposures=…) (u["extra_scenes"]): frame 2 and frame 3 of the burst,
in the size of the main scene. Each is exposed like the main exposure (core function u["expose"], time of the first
frame), as multi_exposure_src does with the weights of burst_frame_weights.
"""

from __future__ import annotations

import numpy as np

__all__ = ["exposure_sum", "parity_info"]


def exposure_sum(log_h: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """log_h (h, w, 3) log10 H of the main exposure (frame 1); ctx: px (unused, the frames have the image size).

    u: amount (0 … 1, 0 = off), manifest (multiple exposure selected = off), extra_scenes (further frames, XYZ (h, w, 3)),
    expose (core function), viewfinder. H' = mix(H, (H_r, H_g of frame 2, H_b of frame 3), amount). Off (log_h
    unchanged) with amount 0, in the viewfinder, with the multiple exposure selected or with fewer than two frames.
    """
    amount = float(np.float32(np.clip(u["amount"], 0.0, 1.0)))
    if not amount > 0.0 or u.get("viewfinder", False):
        return log_h
    me = ((u.get("manifest") or {}).get("modules") or {}).get("multi_exposure")
    if me and me.get("selected"):
        return log_h
    scenes = u.get("extra_scenes") or []
    if len(scenes) < 2:
        return log_h
    h, w = log_h.shape[:2]
    green = (10.0 ** u["expose"](scenes[0])).reshape(h, w, 3)[..., 1]
    blue = (10.0 ** u["expose"](scenes[1])).reshape(h, w, 3)[..., 2]
    lin = 10.0 ** log_h
    sep = np.stack([lin[..., 0], green, blue], axis=-1)
    lin = lin + (sep - lin) * np.float32(amount)
    return np.log10(np.maximum(lin, 1e-12)).astype(log_h.dtype, copy=False)


def parity_info(case: str, manifest: dict) -> dict:
    """The burst cases get two further frames (burst_frames: the chart moved sideways, cli._parity_burst; written as the
    case's exposures); the case trichrome_single has none (single frame: identity)."""
    return {} if case == "trichrome_single" else {"burst_frames": 2}
