"""Tests for the fingerprint of the lab outputs (lab/tools/lab_output_digest.py, Plan 5a)."""

import importlib.util
import json
import sys
from pathlib import Path

TOOL = Path(__file__).resolve().parents[1] / "tools" / "lab_output_digest.py"
_spec = importlib.util.spec_from_file_location("lab_output_digest", TOOL)
digest = importlib.util.module_from_spec(_spec)
sys.modules["lab_output_digest"] = digest
_spec.loader.exec_module(digest)


def parity(cases: dict, disabled=None) -> dict:
    return {"shape": [4, 6, 3], "dtype": "float32", "input": "input.bin",
            "disabled": disabled if disabled is not None else ["grain", "adjacency"], "cases": cases}


def write(root: Path, rel: str, content) -> Path:
    p = root / rel
    p.parent.mkdir(parents=True, exist_ok=True)
    if isinstance(content, bytes):
        p.write_bytes(content)
    else:
        p.write_text(json.dumps(content, indent=2), encoding="utf-8")
    return p


def test_digest_ignores_uniforms(tmp_path):
    """Names and values in cases.*.uniforms do not count; the values only back the image comparisons of the device tests."""
    a = write(tmp_path / "a", "parity.json", parity({"halation": {"uniforms": {"halation": 1.0}, "file": "x.bin"}}))
    b = write(tmp_path / "b", "parity.json",
              parity({"halation": {"uniforms": {"halation.strength": 1.0}, "file": "x.bin"}}))
    c = write(tmp_path / "c", "parity.json", parity({"halation": {"uniforms": {"halation": 1.0}, "file": "y.bin"}}))
    v = write(tmp_path / "v", "parity.json", parity({"halation": {"uniforms": {"halation": 2.5}, "file": "x.bin"}}))
    assert digest.file_digest(a) == digest.file_digest(b)
    assert digest.file_digest(a) == digest.file_digest(v)  # even a different value goes unnoticed here
    assert digest.file_digest(a) != digest.file_digest(c)  # everything except uniforms still counts
    # outside parity.json, fields named uniforms count as well
    m1 = write(tmp_path / "d", "manifest.json", {"cases": {"k": {"uniforms": {"a": 1}}}})
    m2 = write(tmp_path / "e", "manifest.json", {"cases": {"k": {"uniforms": {"b": 1}}}})
    assert digest.file_digest(m1) != digest.file_digest(m2)


def test_digest_ignores_frame_and_disabled(tmp_path):
    a = write(tmp_path / "a", "parity.json", parity({"k": {"uniforms": {}, "file": "x.bin"}}))
    b = write(tmp_path / "b", "parity.json",
              parity({"k": {"uniforms": {}, "file": "x.bin", "frame": {"x": 1}}}, disabled=["anders"]))
    c = write(tmp_path / "c", "parity.json", parity({"k": {"uniforms": {}, "file": "x.bin"}}) | {"dtype": "float16"})
    assert digest.file_digest(a) == digest.file_digest(b)
    assert digest.file_digest(a) != digest.file_digest(c)
    # canonical: indentation and key order do not count
    d = tmp_path / "d" / "parity.json"
    d.parent.mkdir()
    d.write_text(json.dumps(dict(reversed(list(json.loads(a.read_text()).items())))), encoding="utf-8")
    assert digest.file_digest(a) == digest.file_digest(d)


def test_digest_ignores_bake_seconds(tmp_path):
    """bakeSeconds in manifest.json is a measured bake time (preview.bake) and varies from run to run."""
    a = write(tmp_path / "a", "manifest.json", {"bakeSeconds": 0.98, "exposure": {"hWhite": 1.0}})
    b = write(tmp_path / "b", "manifest.json", {"bakeSeconds": 0.97, "exposure": {"hWhite": 1.0}})
    c = write(tmp_path / "c", "manifest.json", {"bakeSeconds": 0.98, "exposure": {"hWhite": 2.0}})
    assert digest.file_digest(a) == digest.file_digest(b)
    assert digest.file_digest(a) != digest.file_digest(c)


def make_out(root: Path, files: dict) -> Path:
    for rel, content in files.items():
        write(root, rel, content)
    return root


def test_compare_reports_changed_and_new(tmp_path):
    before = make_out(tmp_path / "before", {"preview/f/a.bin": b"1", "preview/f/b.bin": b"2",
                                             "pack_ref/p/c.bin": b"3", "other/ignored.bin": b"0"})
    ref = tmp_path / "ref.txt"
    assert digest.main(["--root", str(before), "--write", str(ref)]) == 0
    assert "ignored" not in ref.read_text(encoding="utf-8")  # only preview/ and pack_ref/
    assert digest.main(["--root", str(before), "--compare", str(ref)]) == 0
    after = make_out(tmp_path / "after", {"preview/f/a.bin": b"1", "preview/f/b.bin": b"X",
                                           "pack_ref/p/new.bin": b"4"})
    res = digest.compare(digest.read_digest(ref), digest.collect(after))
    assert res.changed == ["preview/f/b.bin"]
    assert res.missing == ["pack_ref/p/c.bin"]
    assert res.new == ["pack_ref/p/new.bin"]
    assert digest.main(["--root", str(after), "--compare", str(ref)]) == 1


def test_allow_changed_only_covers_matching(tmp_path):
    before = make_out(tmp_path / "before", {"preview/f/a.bin": b"1", "preview/g/b.bin": b"2"})
    ref = tmp_path / "ref.txt"
    digest.main(["--root", str(before), "--write", str(ref)])
    after = make_out(tmp_path / "after", {"preview/f/a.bin": b"X", "preview/g/b.bin": b"2",
                                           "preview/g/new.bin": b"3"})
    args = ["--root", str(after), "--compare", str(ref)]
    assert digest.main(args + ["--allow-changed", "preview/f/*", "--allow-new", "preview/g/*"]) == 0
    # the pattern for changes does not cover new files and vice versa
    assert digest.main(args + ["--allow-changed", "preview/*"]) == 1
    assert digest.main(args + ["--allow-new", "preview/*"]) == 1
    # a pattern that does not match the changed file does not cover it
    assert digest.main(args + ["--allow-changed", "preview/g/*", "--allow-new", "preview/g/*"]) == 1


def test_missing_file_alone_fails(tmp_path):
    """A missing file alone (nothing changed, nothing new) gives exit code 1, even with patterns for everything."""
    before = make_out(tmp_path / "before", {"preview/f/a.bin": b"1", "preview/f/b.bin": b"2"})
    ref = tmp_path / "ref.txt"
    digest.main(["--root", str(before), "--write", str(ref)])
    after = make_out(tmp_path / "after", {"preview/f/a.bin": b"1"})
    res = digest.compare(digest.read_digest(ref), digest.collect(after))
    assert (res.changed, res.missing, res.new) == ([], ["preview/f/b.bin"], [])
    args = ["--root", str(after), "--compare", str(ref)]
    assert digest.main(args) == 1
    assert digest.main(args + ["--allow-changed", "*", "--allow-new", "*"]) == 1
