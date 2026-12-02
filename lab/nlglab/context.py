"""Context that travels through the pipeline with the image (01, §3: context metadata)."""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import Callable

import numpy as np

# Exposure constants per ISO 2720 / ISO 12232
Q_LENS = 0.65  # lens factor q
K_METER = 12.5  # calibration constant for reflected-light metering


@dataclass
class VirtualCamera:
    exposure_comp_ev: float = 0.0
    exposure_index: float | None = None  # None = nominal speed of the film
    shutter_s: float = 1 / 125
    f_number: float | None = None  # aperture of the virtual lens (None = reference aperture of the lens preset)


@dataclass
class FilmInfo:
    iso: float
    exposure_index: float
    log10_h_mid_box: float  # gray card (18 %) at nominal speed, EV 0
    log10_h_mid: float  # gray card at the set exposure index and compensation
    reference_illuminant: np.ndarray
    reference_label: str


@dataclass
class SilverImage:
    """Retained silver (bleach bath skipped, 13 §5.1): D_Ag = r · Σₖ wₖ · max(aₖ − fogₖ, 0)."""

    spectrum: np.ndarray  # (81,) spectral density, 1 at 550 nm
    weights: np.ndarray  # (n,) silver per dye amount above the fog
    fog: np.ndarray  # (n,)
    retained: float  # fraction r
    compensate: bool = True  # lab compensates the density at the gray card (scan exposure, printing light determination)

    def density(self, amounts: np.ndarray) -> np.ndarray:
        return self.retained * (np.maximum(amounts - self.fog, 0.0) @ self.weights)


@dataclass
class DyeModel:
    """Spectral densities of the dyes (rows in layer order R, G, B) and of the base,
    optionally with retained silver (component model, 13 §2 V4)."""

    dyes: np.ndarray  # (n, 81)
    base: np.ndarray  # (81,)
    names: tuple[str, ...]
    silver: SilverImage | None = None

    def transmittance(self, amounts: np.ndarray, calibration: bool = False) -> np.ndarray:
        """Spectral transmittance for dye amounts (N, n) → (N, 81). calibration=True: without silver, like the
        normally processed film against which scanner and viewing are calibrated. calibration="gray": with
        silver (calibrating the gray card when the lab compensates the density)."""
        d = amounts @ self.dyes + self.base
        if self.silver is not None and (not calibration or calibration == "gray"):
            d = d + self.silver.density(amounts)[:, None] * self.silver.spectrum
        return 10.0 ** -d


FORMATS_MM = {  # width × height of the virtual film format
    "135": (36.0, 24.0),
    "120-6x6": (56.0, 56.0),
    "120-6x7": (70.0, 56.0),
    "120-6x4.5": (56.0, 41.5),
    "4x5": (120.0, 95.0),
}


@dataclass
class Context:
    illuminant: np.ndarray  # scene illuminant, normalized (white reflector: Y = 1)
    illuminant_label: str
    camera: VirtualCamera = field(default_factory=VirtualCamera)
    film_format: str = "135"
    um_per_px: float = 9.0  # µm on the virtual film per image pixel
    seed: int = 0
    film: FilmInfo | None = None
    dyes: DyeModel | None = None
    film_probe: Callable[[np.ndarray], np.ndarray] | None = None  # neutral series under the conditions of this capture
    reference_probe: Callable[[np.ndarray], np.ndarray] | None = None  # same series with standard processing (calibration)
    notes: list[str] = field(default_factory=list)
    extras: dict = field(default_factory=dict)  # intermediate results for later plugins (e.g. grain-free density)
    sources: dict = field(default_factory=dict)  # side inputs: further scenes (multiple exposure), image sequences

    def set_geometry(self, width_px: int, height_px: int) -> None:
        """Pixel size from the format: the longer image side corresponds to the longer format side."""
        w_mm, h_mm = FORMATS_MM[self.film_format]
        self.um_per_px = 1000.0 * max(w_mm, h_mm) / max(width_px, height_px)

    def note(self, text: str) -> None:
        if text not in self.notes:
            self.notes.append(text)
