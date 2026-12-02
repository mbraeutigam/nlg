"""Plugin base and parameter schema (01, §2 and §12).

Lives outside nlglab.plugins so that the module plugins (modules/<id>/lab.py) can load it without an import cycle:
nlglab/plugins/__init__.py loads the module registry (nlglab.gen.modules), and that loads all lab.py files.
"""

from __future__ import annotations

from dataclasses import dataclass
from pathlib import Path
from typing import Any, ClassVar

import numpy as np

from .spectral import is_placeholder

CHUNK = 65536  # pixels per compute block in spectral operations


@dataclass(frozen=True)
class Param:
    """One parameter: type, default value, unit, range, level (basic/expert)."""

    kind: str  # number | enum | bool | object | list | spectrum | curve
    default: Any = None
    unit: str = ""
    range: tuple[float, float] | None = None
    choices: tuple[str, ...] | None = None
    fields: dict[str, "Param"] | None = None
    level: str = "basic"
    # unit and doc land in the signed schema.json of the app pack: they stay German so the pack stays byte-identical
    doc: str = ""
    optional: bool = False  # None allowed (e.g. "compute from norm")


def validate_values(schema: dict[str, Param], values: dict | None, path: str = "") -> dict:
    """Checks values against the schema and fills in defaults. Error messages in English."""
    values = dict(values or {})
    unknown = sorted(set(values) - set(schema))
    if unknown:
        raise ValueError(f"Unknown parameters in {path or 'values'}: {', '.join(unknown)}")
    out: dict[str, Any] = {}
    for name, p in schema.items():
        full = f"{path}{name}"
        v = values.get(name, p.default)
        if p.kind == "object":
            out[name] = validate_values(p.fields or {}, v, full + ".")
            continue
        if v is None:
            if p.optional:
                out[name] = None
                continue
            raise ValueError(f"Parameter {full} is missing.")
        if p.kind == "number":
            try:
                v = float(v)
            except (TypeError, ValueError) as exc:
                raise ValueError(f"{full}: number expected, got {v!r}.") from exc
            if p.range and not (p.range[0] <= v <= p.range[1]):
                raise ValueError(f"{full} = {v:g} is outside {p.range[0]:g} … {p.range[1]:g} {p.unit}".rstrip())
        elif p.kind == "enum":
            if v not in (p.choices or ()):
                raise ValueError(f"{full} = {v!r} is not allowed. Possible: {', '.join(p.choices or ())}")
        elif p.kind == "bool":
            v = bool(v)
        elif p.kind == "list":
            if not isinstance(v, (list, tuple)) or not all(isinstance(i, dict) for i in v):
                raise ValueError(f"{full}: list of objects expected.")
            v = [dict(i) for i in v]
        elif p.kind in ("spectrum", "curve"):
            if not (isinstance(v, str) and v.startswith("asset:")):
                raise ValueError(f"{full}: reference of the form 'asset:path' expected.")
        out[name] = v
    return out


def iter_params(schema: dict[str, Param], prefix: str = ""):
    """All leaf parameters with path, e.g. ('balance.cctK', Param)."""
    for name, p in schema.items():
        if p.kind == "object":
            yield from iter_params(p.fields or {}, f"{prefix}{name}.")
        else:
            yield f"{prefix}{name}", p


class Plugin:
    """A processing step with input/output domain and parameter schema."""

    id: ClassVar[str]
    version: ClassVar[str]
    title: ClassVar[str]
    domain_in: ClassVar[str]
    domain_out: ClassVar[str]
    schema: ClassVar[dict[str, Param]]
    spatial: ClassVar[bool] = False  # works with neighboring pixels (not in the film probe)
    stochastic: ClassVar[bool] = False  # random (not in the film probe)
    changes_film: ClassVar[str] = ""  # creative block that changes the film itself: note in the status (13, §2)

    def __init__(self, values: dict, root: Path):
        self.values = values
        self.root = Path(root)
        self.placeholder_assets: list[str] = []

    @property
    def short(self) -> str:
        return self.id.split(".", 2)[-1]  # nlg.op.develop → develop, nlg.mod.filter → filter

    def asset(self, ref: str) -> Path:
        path = self.root / ref.removeprefix("asset:")
        if not path.exists():
            raise FileNotFoundError(f"{self.id}: file is missing: {path}")
        if is_placeholder(path):
            self.placeholder_assets.append(ref)
        return path

    def prepare(self, ctx) -> None:  # pragma: no cover - default: nothing to prepare
        pass

    def apply(self, data: np.ndarray, ctx) -> np.ndarray:  # pragma: no cover
        return data
