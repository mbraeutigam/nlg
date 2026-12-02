"""Build the pipeline from presets, check domains, prepare and run (01, §5–6).

Roles in the recipe (13, §2 V1): `film` and `output` one preset each; `lens`, `filter`, `capture`, `lab` and
`darkroom` any number (creative blocks). All plugins are merged into one chain by their physical order
(`plugins.ORDER`); the domain check ensures that the result makes sense.
"""

from __future__ import annotations

import copy
from dataclasses import dataclass, field
from typing import Any

import numpy as np

from .context import Context
from .plugins import get_plugin_class, plugin_rank
from .plugins.base import Plugin
from .presets import PresetLibrary, ResolvedPreset, _flatten as _flatten_look, apply_group_from, apply_overrides, set_value
from .plugins.base import validate_values

ROLES = ("film", "output")
EXTRA_ROLES = ("lens", "filter", "capture", "lab", "darkroom")
ALL_ROLES = ROLES + EXTRA_ROLES


@dataclass
class Pipeline:
    plugins: list[Plugin]
    presets: dict[str, ResolvedPreset]
    extras: dict[str, list[ResolvedPreset]] = field(default_factory=dict)

    @property
    def status(self) -> str:
        """Status of the film: changes to scan/print are lab work and do not count (docs/09, §4.4)."""
        return self.presets["film"].status

    @property
    def film_changes(self) -> list[str]:
        """Creative blocks that change the film itself (e.g. "aged"); they appear in the status (13, §2)."""
        return sorted({p.changes_film for p in self.plugins if p.changes_film})

    @property
    def status_label(self) -> str:
        return ", ".join([self.status, *self.film_changes])

    def refs(self) -> dict[str, Any]:
        out: dict[str, Any] = {role: p.ref for role, p in self.presets.items()}
        for role, items in self.extras.items():
            if items:
                out[role] = [p.ref for p in items]
        return out


def check_domains(plugins: list[Plugin]) -> None:
    current = "scene.linear"
    for p in plugins:
        if p.domain_in != current:
            raise ValueError(f"{p.id} expects '{p.domain_in}', but '{current}' is present at this point.")
        current = p.domain_out
    if current != "output.linear":
        raise ValueError(f"The chain ends in '{current}' instead of 'output.linear'.")


def _split_role(key: str) -> tuple[str, str]:
    role, sep, rest = key.partition("/")
    if not sep or role not in ALL_ROLES:
        raise ValueError(f"'{key}': form 'role/target.parameter' with role {', '.join(ALL_ROLES)} expected.")
    return role, rest


def _apply_extra_override(presets: list[ResolvedPreset], key: str, value: Any, role: str) -> None:
    target = key.partition(".")[0]
    hits = [p for p in presets if any(e.short == target or e.group == target for e in p.chain)]
    if len(hits) != 1:
        names = ", ".join(p.id for p in presets) or "none"
        raise KeyError(f"'{role}/{key}': target '{target}' {'is missing' if not hits else 'is ambiguous'} (presets: {names}).")
    apply_overrides(hits[0], {key: value})


def build(
    library: PresetLibrary,
    film: str,
    output: str | None = None,
    overrides: dict[str, Any] | None = None,
    groups_from: dict[str, str] | None = None,
    extras: dict[str, list[str]] | None = None,
) -> Pipeline:
    presets = {"film": library.resolve(film)}
    extra_presets: dict[str, list[ResolvedPreset]] = {}
    for role, refs in (extras or {}).items():
        if role not in EXTRA_ROLES:
            raise ValueError(f"Unknown role '{role}'. Possible: {', '.join(EXTRA_ROLES)}")
        extra_presets[role] = [library.resolve(r) for r in ([refs] if isinstance(refs, str) else refs)]
    default_output = presets["film"].defaults.get("output", "nlg.scan.neutral")
    if any(e.plugin_id == "nlg.op.cross-process" for ps in extra_presets.values() for p in ps for e in p.chain):
        # Cross processing (13, §5.2): slide in the negative process is scanned, negative in the slide process is viewed
        film_type = library.find(film).get("type", "")
        if film_type == "bw" or "bw" in film_type:
            raise ValueError("Cross processing exists only for color films.")
        default_output = "nlg.scan.neutral" if film_type == "reversal" else "nlg.view.lighttable"
    presets["output"] = library.resolve(output or default_output)
    look = library.find(film).get("scanLook")
    if look and any(e.short == "scan" for e in presets["output"].chain):  # lab character of the film (docs/02 §2.7)
        for key, value in _flatten_look("scan.look.", look):
            set_value(presets["output"].chain, key, value)
        e = next(e for e in presets["output"].chain if e.short == "scan")
        e.values = validate_values(get_plugin_class(e.plugin).schema, e.values, f"{presets['output'].id}/scan.")
    plook = library.find(film).get("printLook")
    pe = next((e for e in presets["output"].chain if e.short in ("print", "paper-color")), None)
    if plook and pe is not None:  # printLook of the film: printing light points (character) as lookPoints into the print
        for key, value in plook.items():
            set_value(presets["output"].chain, f"{pe.short}.lookPoints.{key}", value)
        pe.values = validate_values(get_plugin_class(pe.plugin).schema, pe.values, f"{presets['output'].id}/{pe.short}.")
    for key, source in (groups_from or {}).items():
        role, group = _split_role(key)
        if role not in ROLES:
            raise ValueError(f"Taking over groups works only for film and output, not for '{role}'.")
        apply_group_from(presets[role], group, library.resolve(source))
    by_role: dict[str, dict[str, Any]] = {r: {} for r in ALL_ROLES}
    for key, value in (overrides or {}).items():
        role, rest = _split_role(key)
        by_role[role][rest] = value
    for role, values in by_role.items():
        if not values:
            continue
        if role in ROLES:
            apply_overrides(presets[role], values)
        else:
            for k, v in values.items():
                _apply_extra_override(extra_presets.get(role, []), k, v, role)
    entries = [(e, r) for r in ROLES for e in presets[r].chain]
    entries += [(e, r) for r in EXTRA_ROLES for p in extra_presets.get(r, []) for e in p.chain]
    entries.sort(key=lambda er: plugin_rank(er[0].plugin_id))  # stable: equal plugins keep their order
    plugins = [get_plugin_class(e.plugin)(e.values, library.root) for e, _r in entries]
    check_domains(plugins)
    return Pipeline(plugins, presets, extra_presets)


def prepare(pipeline: Pipeline, ctx: Context) -> None:
    """Prepare all plugins. After development a film probe for neutral series is available."""
    done: list[Plugin] = []
    for p in pipeline.plugins:
        p.prepare(ctx)
        done.append(p)
        if p.domain_out == "film.density" and not (p.spatial or p.stochastic):
            stage = [q for q in done if q.domain_in in ("film.exposure", "film.density") and not (q.spatial or q.stochastic)]
            ctx.film_probe = _probe(stage, ctx)
            ctx.reference_probe = _probe(stage, ctx, reference=True)
    for p in pipeline.plugins:
        if p.placeholder_assets:
            ctx.note(f"{p.id} uses placeholder data ({len(p.placeholder_assets)} files).")


def _probe(stage: list[Plugin], ctx: Context, reference: bool = False):
    """Neutral exposure series through the non-spatial film plugins. reference=True: standard processing
    (no push, contrast 1, reciprocity as at the sensitometer time, fresh film). Scanner and projection
    calibrate with it, so that settings and capture conditions remain visible in the image."""

    def probe(exposure: np.ndarray) -> np.ndarray:
        run_ctx = ctx
        if reference:
            run_ctx = copy.copy(ctx)
            run_ctx.extras = {**ctx.extras, "reference": True}
        data = np.asarray(exposure, dtype=float).reshape(-1, 1, 3)
        for q in stage:
            data = q.apply(data, run_ctx)
        return data.reshape(-1, data.shape[-1])

    return probe


def run(pipeline: Pipeline, scene: np.ndarray, ctx: Context) -> np.ndarray:
    data = np.asarray(scene, dtype=float)
    if ctx.extras.get("geometry_from_image", True):
        ctx.set_geometry(data.shape[1], data.shape[0])
    ctx.extras["image_shape"] = data.shape[:2]
    for p in pipeline.plugins:
        data = p.apply(data, ctx)
    return data
