"""IDs with version specification: 'nlg.op.develop@^0', 'nlg.film.warm400@0.1.0'."""

from __future__ import annotations


def parse_ref(ref: str) -> tuple[str, str | None]:
    if "@" in ref:
        ident, constraint = ref.split("@", 1)
        return ident.strip(), constraint.strip()
    return ref.strip(), None


def _version_tuple(text: str) -> tuple[int, ...]:
    parts = [int(p) for p in str(text).split(".") if p != ""]
    return tuple(parts + [0] * (3 - len(parts)))


def version_matches(version: str, constraint: str | None) -> bool:
    """'^1.2' = same major version and at least 1.2.0; without '^' exact version."""
    if not constraint:
        return True
    v = _version_tuple(version)
    if constraint.startswith("^"):
        c = _version_tuple(constraint[1:])
        return v[0] == c[0] and v >= c
    return v == _version_tuple(constraint)
