"""Registered plugins (IDs without original names, see docs/06)."""

from __future__ import annotations

from ..refs import parse_ref, version_matches
from .base import Plugin
from .paper import PaperBW, Reflection
from .develop import Develop
from .dyes import Dyes
from .film_exposure import FilmExposure
from .neutral_view import NeutralView
from .print_film import PaperColor, Print
from .projection import Projection
from .reciprocity import Reciprocity
from .scan import Scan

# Core plugins of the film model (modules_schema.CORE_PLUGINS, spec §5.1, R47): stay core with their own schema
REGISTRY: dict[str, type[Plugin]] = {
    cls.id: cls
    for cls in (FilmExposure, Reciprocity, Develop, Dyes, Print, PaperColor, PaperBW, Reflection, Scan, Projection,
                NeutralView)
}
# All other plugins come from the modules (PLUGIN in modules/<id>/lab.py, field plugin in module.yaml), including the
# lab-only modules (lab_only, Plan 5a task 7: front filter, film aging, cross processing, silver retention,
# long exposure, sandwich, pinhole camera, defocus, stars, irradiation). Load only after the core plugins: gen.modules
# loads all lab.py files that need only nlglab.plugin_base.
from ..gen.modules import PLUGIN_CLASSES  # noqa: E402

REGISTRY.update(PLUGIN_CLASSES)

# Physical order (01 §4, 03 §2, 13 §2 V1): plugins of all roles are slotted in accordingly.
ORDER = (
    "nlg.op.stack",  # SOURCE: image sequence → scene light (long exposure)
    "nlg.mod.filter", "nlg.op.graduated",  # SPECTRAL: folded into the exposure
    "nlg.op.pinhole",  # OPTICS: pinhole/zone plate replaces the lens
    "nlg.op.diffusion", "nlg.op.defocus", "nlg.op.glow", "nlg.op.starburst", "nlg.op.veil",  # front filter, bokeh, aberration, diffraction, stray light
    "nlg.op.film-exposure", "nlg.op.reciprocity", "nlg.op.multi-exposure", "nlg.op.light-leak",  # EXPOSURE
    "nlg.op.halation", "nlg.op.irradiation",
    "nlg.op.aging", "nlg.op.cross-process", "nlg.op.develop", "nlg.op.second-exposure", "nlg.op.adjacency", "nlg.op.dyes",  # DEVELOPMENT
    "nlg.op.silver-retention", "nlg.op.grain", "nlg.op.sandwich",
    "nlg.op.dodge-burn",  # DARKROOM: acts when exposing the print
    "nlg.op.print", "nlg.op.paper-color", "nlg.op.silver-retention-print", "nlg.op.paper-bw", "nlg.op.second-exposure-paper", "nlg.op.toning",  # PRINT/SCAN
    "nlg.op.scan", "nlg.op.projection", "nlg.op.reflection", "nlg.op.neutral-view",
)


def plugin_rank(ident: str) -> int:
    if ident not in ORDER:
        raise KeyError(f"Plugin '{ident}' has no place in the order (plugins.ORDER).")
    return ORDER.index(ident)


def get_plugin_class(ref: str) -> type[Plugin]:
    ident, constraint = parse_ref(ref)
    cls = REGISTRY.get(ident)
    if cls is None:
        raise KeyError(f"Plugin '{ident}' is not registered. Available: {', '.join(sorted(REGISTRY))}")
    if not version_matches(cls.version, constraint):
        raise KeyError(f"Plugin {ident} has version {cls.version}, required is {constraint}.")
    return cls
