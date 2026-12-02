"""Silver retention (13, §5.1): retained silver in the dye model, shared by the modules silver_retention
(negative) and silver_retention_print (print copy). Formerly nlglab.plugins.creative_process (silver_spectrum and
_SilverBase._install), until Plan 5b, task 5 in nlglab.modkit; bodies moved verbatim (scope cut 7)."""

from __future__ import annotations

import numpy as np

from ..context import SilverImage
from ..spectral import WL

# silver_spectrum is used only by install_silver (and the module's test), hence not in __all__
__all__ = ["install_silver"]


def silver_spectrum() -> np.ndarray:
    """Spectral density of developed silver: nearly neutral, rising slightly toward blue (1 at 550 nm)."""
    return 1.0 + 0.15 * (550.0 - WL) / 170.0


def install_silver(ctx, values: dict, fog: np.ndarray, plugin_id: str) -> None:
    """Put retained silver into the context's dye model (ctx.dyes.silver, SilverImage).

    values: values of the plugin (retained, weights.red/green/blue, compensate); fog: dye amount without exposure per
    layer; plugin_id for the error message when no dye model precedes it.
    """
    v = values
    if ctx.dyes is None:
        raise RuntimeError(f"{plugin_id} needs a dye model before it.")
    wts = np.array([v["weights"][k] for k in ("red", "green", "blue")])
    ctx.dyes.silver = SilverImage(silver_spectrum(), wts, np.asarray(fog, dtype=float), v["retained"], v["compensate"])
