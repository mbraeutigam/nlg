"""DNG → scene.linear (non-white-balanced XYZ) and light source estimate (04, §3).

Thin wrapper around the own raw stage (raw.py, same rules as the engine).
"""

from __future__ import annotations

from dataclasses import dataclass
from pathlib import Path

import numpy as np

from ..spectral import illuminant_from_cct


@dataclass
class DngScene:
    xyz: np.ndarray  # (H, W, 3), gray card of the exposure meter = 0.18
    illuminant: np.ndarray
    cct: float
    meter_scale: float
    clipped_share: float


def load(path: Path, max_size: int | None = 2400, meter: str = "center") -> DngScene:
    from . import raw

    s = raw.develop_scene(raw.read_dng(Path(path)), meter=meter, max_size=max_size)
    return DngScene(xyz=s.xyz, illuminant=illuminant_from_cct(s.cct), cct=s.cct, meter_scale=s.meter_scale,
                    clipped_share=s.clipped_share)
