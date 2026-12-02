"""Fingerprint of the lab outputs that the device tests read (Plan 5a, scope cut 7).

Usage:
    lab/.venv/bin/python lab/tools/lab_output_digest.py --write lab/out/plan5_lab_before.txt
    lab/.venv/bin/python lab/tools/lab_output_digest.py --compare lab/out/plan5_lab_before.txt \
        [--allow-new <glob> …] [--allow-changed <glob> …]

Covers all files under <root>/preview/ and <root>/pack_ref/ (default for root: lab/out).
- JSON: SHA-256 of the canonical JSON (sort_keys, without whitespace). In parity.json, `disabled` (text for humans)
  as well as `cases.*.uniforms` and `cases.*.frame` do not count. This applies to the names as well as to the values in
  `cases.*.uniforms`: a changed uniform number is not noticed here, only the image comparisons of the device tests protect
  it. The engine does not read `disabled` (engine/tests/*.cpp). In manifest.json, `bakeSeconds` does not count (measured
  bake time; the engine does not read it).
- All other files (.bin, .npy, .npz …): SHA-256 of the bytes.

--compare reports changed, missing and new files. Exit code 1 if a deviation is not covered by --allow-changed
(changed files) or --allow-new (new files); missing files are always a deviation. The patterns
apply to the path relative to root (fnmatch, `*` also matches `/`).
"""

from __future__ import annotations

import argparse
import fnmatch
import hashlib
import json
import sys
from dataclasses import dataclass, field
from pathlib import Path

SUBDIRS = ("preview", "pack_ref")
DEFAULT_ROOT = Path(__file__).resolve().parents[1] / "out"
PARITY_IGNORED_TOP = ("disabled",)
PARITY_IGNORED_CASE = ("uniforms", "frame")
MANIFEST_IGNORED_TOP = ("bakeSeconds",)  # measured bake time (preview.bake), fluctuates on every run


def _canonical_json(path: Path) -> bytes:
    data = json.loads(path.read_text(encoding="utf-8"))
    if path.name == "parity.json" and isinstance(data, dict):
        for key in PARITY_IGNORED_TOP:
            data.pop(key, None)
        for case in (data.get("cases") or {}).values():
            if isinstance(case, dict):
                for key in PARITY_IGNORED_CASE:
                    case.pop(key, None)
    if path.name == "manifest.json" and isinstance(data, dict):
        for key in MANIFEST_IGNORED_TOP:
            data.pop(key, None)
    return json.dumps(data, sort_keys=True, separators=(",", ":"), ensure_ascii=False).encode("utf-8")


def file_digest(path: Path) -> str:
    """SHA-256 of an output file (JSON canonical, otherwise the bytes)."""
    payload = _canonical_json(path) if path.suffix == ".json" else path.read_bytes()
    return hashlib.sha256(payload).hexdigest()


def collect(root: Path) -> dict[str, str]:
    """Path relative to root -> SHA-256, for all files under preview/ and pack_ref/."""
    out = {}
    for sub in SUBDIRS:
        base = root / sub
        if not base.is_dir():
            continue
        for p in sorted(base.rglob("*")):
            if p.is_file():
                out[p.relative_to(root).as_posix()] = file_digest(p)
    return out


def write_digest(digests: dict[str, str], path: Path) -> None:
    lines = [f"{h}  {rel}\n" for rel, h in sorted(digests.items())]
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text("".join(lines), encoding="utf-8")


def read_digest(path: Path) -> dict[str, str]:
    out = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        if line.strip():
            h, rel = line.split("  ", 1)
            out[rel] = h
    return out


@dataclass
class Comparison:
    changed: list[str] = field(default_factory=list)
    missing: list[str] = field(default_factory=list)
    new: list[str] = field(default_factory=list)


def compare(before: dict[str, str], after: dict[str, str]) -> Comparison:
    res = Comparison()
    for rel in sorted(before.keys() | after.keys()):
        if rel not in after:
            res.missing.append(rel)
        elif rel not in before:
            res.new.append(rel)
        elif before[rel] != after[rel]:
            res.changed.append(rel)
    return res


def _covered(rel: str, patterns: list[str]) -> bool:
    return any(fnmatch.fnmatchcase(rel, pat) for pat in patterns)


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--root", type=Path, default=DEFAULT_ROOT, help="root of the lab outputs (default: lab/out)")
    mode = ap.add_mutually_exclusive_group(required=True)
    mode.add_argument("--write", type=Path, metavar="FILE", help="write fingerprint")
    mode.add_argument("--compare", type=Path, metavar="FILE", help="compare with a stored fingerprint")
    ap.add_argument("--allow-new", nargs="+", action="extend", default=[], metavar="GLOB")
    ap.add_argument("--allow-changed", nargs="+", action="extend", default=[], metavar="GLOB")
    args = ap.parse_args(argv)

    current = collect(args.root)
    if args.write:
        write_digest(current, args.write)
        print(f"{len(current)} files -> {args.write}")
        return 0

    res = compare(read_digest(args.compare), current)
    failed = False
    for label, items, patterns in (("changed", res.changed, args.allow_changed),
                                   ("missing", res.missing, []),
                                   ("new", res.new, args.allow_new)):
        for rel in items:
            ok = _covered(rel, patterns)
            failed |= not ok
            print(f"{label:9s}{' (allowed)' if ok else ''}  {rel}")
    print(f"{len(current)} files, {len(res.changed)} changed, {len(res.missing)} missing, {len(res.new)} new: "
          + ("DEVIATION" if failed else "same"))
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
