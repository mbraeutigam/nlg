"""Protection against packs that the app rejects or in which films are missing (audit 2026-11-24)."""
from argparse import Namespace

import pytest

from nlglab import cli, pack_sign


def test_export_of_single_films_needs_a_target_folder():
    assert cli.cmd_pack_export(Namespace(films="warm400", o=None)) == 2


def test_app_pack_without_key_is_an_error(monkeypatch, tmp_path):
    monkeypatch.setattr(pack_sign, "DEFAULT_KEY", tmp_path / "fehlt.key")
    with pytest.raises(RuntimeError):
        pack_sign.sign_if_key(pack_sign.APP_PACK, log=lambda *_: None)
    pack_sign.sign_if_key(tmp_path, log=lambda *_: None)  # test folder: only a notice


def test_key_must_match_the_engine(monkeypatch, tmp_path):
    key = tmp_path / "anderer.key"
    pack_sign.keygen(key)
    (tmp_path / "pack").mkdir()
    with pytest.raises(RuntimeError):
        pack_sign.sign(tmp_path / "pack", key)


@pytest.fixture
def no_writes(monkeypatch):
    """Replace export and schema with stubs: the test never writes to the real pack of the app."""
    from nlglab import pack, pack_adjust

    calls = []
    monkeypatch.setattr(pack, "export_all", lambda *a, **k: calls.append("export"))
    monkeypatch.setattr(pack_adjust, "add_schema", lambda *a, **k: calls.append("schema"))
    return calls


def _app_args():
    return [(cli.cmd_pack_export, Namespace(films=None, o=None)), (cli.cmd_pack_schema, Namespace(pack=None))]


def test_app_pack_without_key_stops_before_writing(monkeypatch, tmp_path, no_writes):
    monkeypatch.setattr(pack_sign, "DEFAULT_KEY", tmp_path / "fehlt.key")
    for cmd, args in _app_args():
        assert cmd(args) == 2
    assert no_writes == []


def test_app_pack_with_wrong_key_stops_before_writing(monkeypatch, tmp_path, no_writes):
    key = tmp_path / "anderer.key"
    pack_sign.keygen(key)
    monkeypatch.setattr(pack_sign, "DEFAULT_KEY", key)
    for cmd, args in _app_args():
        assert cmd(args) == 2
    assert no_writes == []


def test_app_pack_with_matching_key_runs(monkeypatch, tmp_path, no_writes):
    key = tmp_path / "passend.key"
    public = pack_sign.keygen(key)
    monkeypatch.setattr(pack_sign, "DEFAULT_KEY", key)
    monkeypatch.setattr(pack_sign, "engine_public_hex", lambda: public)
    for cmd, args in _app_args():
        assert cmd(args) == 0
    assert no_writes == ["export", "schema"]


def test_export_failure_leaves_old_pack_untouched(monkeypatch, tmp_path):
    from nlglab import pack

    out = tmp_path / "packs"
    out.mkdir()
    (out / "alt.txt").write_text("alt")

    def broken(lib, into, target, films, log):
        (into / "basis").mkdir(parents=True)
        (into / "basis" / "halb.bin").write_bytes(b"x")
        raise RuntimeError("Abort in the middle of the export")

    monkeypatch.setattr(pack, "_export_into", broken)
    with pytest.raises(RuntimeError):
        pack.export_all(None, out, ["nlg.film.warm400"], log=lambda *_: None)
    assert [p.name for p in out.iterdir()] == ["alt.txt"]
    assert sorted(p.name for p in tmp_path.iterdir()) == ["packs"]


def test_export_replaces_old_pack(monkeypatch, tmp_path):
    from nlglab import pack

    out = tmp_path / "packs"
    out.mkdir()
    (out / "alt.txt").write_text("alt")
    seen = {}

    def ok(lib, into, target, films, log):
        seen["into"], seen["target"] = into, target
        into.mkdir(parents=True)
        (into / "neu.txt").write_text("neu")

    monkeypatch.setattr(pack, "_export_into", ok)
    pack.export_all(None, out, ["nlg.film.warm400"], log=lambda *_: None)
    assert seen == {"into": tmp_path / "packs.tmp", "target": out}
    assert [p.name for p in out.iterdir()] == ["neu.txt"]
    assert sorted(p.name for p in tmp_path.iterdir()) == ["packs"]


def test_signing_in_tmp_folder_counts_as_app_pack(monkeypatch, tmp_path):
    monkeypatch.setattr(pack_sign, "DEFAULT_KEY", tmp_path / "fehlt.key")
    with pytest.raises(RuntimeError):
        pack_sign.sign_if_key(tmp_path, log=lambda *_: None, target=pack_sign.APP_PACK)


def test_verify_accepts_signed_pack_and_reports_changes(monkeypatch, tmp_path):
    key = tmp_path / "test.key"
    public = pack_sign.keygen(key)
    monkeypatch.setattr(pack_sign, "engine_public_hex", lambda: public)
    pack = tmp_path / "pack"
    (pack / "films").mkdir(parents=True)
    (pack / "index.json").write_text("{}")
    (pack / "films" / "a.bin").write_bytes(b"\x00\x01")
    pack_sign.sign(pack, key)
    assert pack_sign.verify(pack, public) == []
    (pack / "films" / "a.bin").write_bytes(b"\x00\x02")
    assert pack_sign.verify(pack, public) == ["films/a.bin: modified"]
    (pack / "films" / "a.bin").unlink()
    assert pack_sign.verify(pack, public) == ["films/a.bin: missing"]


def test_shipped_app_pack_verifies():
    public = pack_sign.engine_public_hex()
    assert public is not None
    assert pack_sign.verify(pack_sign.APP_PACK, public) == []


def test_keygen_creates_private_key_file(tmp_path):
    key = tmp_path / "keys" / "test.key"
    pack_sign.keygen(key)
    assert key.stat().st_mode & 0o777 == 0o600
    assert key.parent.stat().st_mode & 0o777 == 0o700


def test_f32_rejects_non_finite(tmp_path):
    import numpy as np

    from nlglab.pack import _f32

    with pytest.raises(ValueError):
        _f32(tmp_path / "a.bin", np.array([1.0, np.nan]))
    assert not (tmp_path / "a.bin").exists()


def test_add_schema_failure_leaves_pack_untouched(monkeypatch, tmp_path):
    import json

    from nlglab import LAB_ROOT, pack_adjust
    from nlglab.presets import PresetLibrary

    pack = tmp_path / "pack"
    (pack / "films" / "nlg.film.warm400").mkdir(parents=True)
    (pack / "index.json").write_text(json.dumps({"films": [{"id": "nlg.film.warm400"}], "outputs": []}))
    film = pack / "films" / "nlg.film.warm400" / "film.json"
    film.write_text(json.dumps({"id": "nlg.film.warm400"}))

    def broken(*_):
        raise ValueError("schema failed")

    monkeypatch.setattr(pack_adjust, "export_schema", broken)
    with pytest.raises(ValueError):
        pack_adjust.add_schema(PresetLibrary(LAB_ROOT), pack, log=lambda *_: None)
    assert json.loads(film.read_text()) == {"id": "nlg.film.warm400"}
    assert not (pack / "schema.json").exists()


def test_no_pack_output_balances_to_gray():
    """The scan output grayBalance integrate-to-gray (lab automation from the image statistics) has no shader step
    (docs/49 TST-16): no output that a film can get in a pack may use it."""
    import yaml

    from nlglab import LAB_ROOT, pack

    auto = set()
    for f in (LAB_ROOT / "presets" / "output").glob("*.yaml"):
        doc = yaml.safe_load(f.read_text(encoding="utf-8"))
        if "integrate-to-gray" in f.read_text(encoding="utf-8"):
            auto.add(doc["preset"])
    assert auto, "no output with integrate-to-gray found: test out of date"
    used = {o for outs in pack.OUTPUTS_BY_TYPE.values() for o in outs}
    for f in (LAB_ROOT / "presets" / "film").glob("*.yaml"):
        doc = yaml.safe_load(f.read_text(encoding="utf-8"))
        used.update(doc.get("outputs") or [])
        used.add((doc.get("defaults") or {}).get("output"))
    assert not auto & used, f"pack output with integrate-to-gray: {sorted(auto & used)}"
