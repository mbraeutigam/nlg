"""Signed preset packs (docs/01 §9): Ed25519 over a list of the SHA-256 values of all files.

`signature.json` in the pack folder:
    {"payload": "<canonical JSON>", "signature": "<128 hex characters>"}
with payload = {"format": "nlg.packsig/1", "key": "<public key, hex>", "files": {"path": "sha256", …}}
(keys sorted, without spaces). The engine checks the signature over exactly these payload bytes with the
built-in public key and then every file it reads against its hash; files without an entry or with a
different hash are rejected. Users' own presets need no signature (they contain only values).

The private key lives only locally (lab/keys/pack_ed25519.key, not in the repository).
"""

from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path

from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey, Ed25519PublicKey

FORMAT = "nlg.packsig/1"
DEFAULT_KEY = Path(__file__).resolve().parents[1] / "keys" / "pack_ed25519.key"
REPO = Path(__file__).resolve().parents[2]
APP_PACK = REPO / "core" / "presets" / "src" / "main" / "assets" / "packs"
ENGINE_KEY_HEADER = REPO / "engine" / "src" / "film" / "pack_key.h"


def engine_public_hex() -> str | None:
    """Public key that the app checks (pack_key.h); None if the file is missing."""
    import re

    if not ENGINE_KEY_HEADER.exists():
        return None
    m = re.search(r'kPackPublicKey\s*=\s*"([0-9a-f]{64})"', ENGINE_KEY_HEADER.read_text(encoding="utf-8"))
    return m.group(1) if m else None


def keygen(path: Path = DEFAULT_KEY) -> str:
    """Generate a new key (never overwrite an existing one); returns the public key (hex)."""
    path = Path(path)
    if path.exists():
        raise FileExistsError(f"{path} already exists – a new key invalidates all existing packs.")
    key = Ed25519PrivateKey.generate()
    raw = key.private_bytes(serialization.Encoding.Raw, serialization.PrivateFormat.Raw, serialization.NoEncryption())
    path.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
    with os.fdopen(os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), "w", encoding="ascii") as f:
        f.write(raw.hex() + "\n")
    return public_hex(key)


def load_key(path: Path = DEFAULT_KEY) -> Ed25519PrivateKey:
    return Ed25519PrivateKey.from_private_bytes(bytes.fromhex(Path(path).read_text(encoding="ascii").strip()))


def public_hex(key: Ed25519PrivateKey) -> str:
    return key.public_key().public_bytes(serialization.Encoding.Raw, serialization.PublicFormat.Raw).hex()


def file_hashes(pack: Path) -> dict[str, str]:
    pack = Path(pack)
    out = {}
    for f in sorted(pack.rglob("*")):
        if f.is_file() and f.name != "signature.json" and not f.name.startswith("."):
            out[f.relative_to(pack).as_posix()] = hashlib.sha256(f.read_bytes()).hexdigest()
    return out


def sign(pack: Path, key_path: Path = DEFAULT_KEY) -> Path:
    key = load_key(key_path)
    # A key that does not match pack_key.h would yield a valid-looking pack that the app rejects
    expected = engine_public_hex()
    if expected is not None and public_hex(key) != expected:
        raise RuntimeError(f"Key {key_path} does not match {ENGINE_KEY_HEADER.name}: the app would reject the pack")
    payload = json.dumps({"format": FORMAT, "key": public_hex(key), "files": file_hashes(pack)},
                         sort_keys=True, separators=(",", ":"), ensure_ascii=True)
    sig = key.sign(payload.encode("ascii")).hex()
    out = Path(pack) / "signature.json"
    out.write_text(json.dumps({"payload": payload, "signature": sig}, indent=1) + "\n", encoding="ascii", newline="\n")
    return out


def verify(pack: Path, public_key: str) -> list[str]:
    """Checks signature and all files; returns the list of errors (empty = fine)."""
    pack = Path(pack)
    try:
        doc = json.loads((pack / "signature.json").read_text(encoding="ascii"))
        Ed25519PublicKey.from_public_bytes(bytes.fromhex(public_key)).verify(bytes.fromhex(doc["signature"]),
                                                                             doc["payload"].encode("ascii"))
    except Exception as e:  # noqa: BLE001 – any deviation is a signature error
        return [f"Signature invalid: {e!r}"]
    listed = json.loads(doc["payload"])["files"]
    present = file_hashes(pack)
    errors = [f"{p}: not signed" for p in present if p not in listed]
    errors += [f"{p}: modified" for p, h in present.items() if p in listed and listed[p] != h]
    errors += [f"{p}: missing" for p in listed if p not in present]
    return errors


def app_pack_key_error(target: Path) -> str | None:
    """Checks the target before the first write. If it is the app's pack, the key must exist and match
    pack_key.h. Returns: error message or None."""
    if Path(target).resolve() != APP_PACK.resolve():
        return None
    if not DEFAULT_KEY.exists():
        return f"No key under {DEFAULT_KEY}: the app pack would stay unsigned. Copy the key from the main checkout."
    if public_hex(load_key(DEFAULT_KEY)) != engine_public_hex():
        return f"Key {DEFAULT_KEY} does not match {ENGINE_KEY_HEADER.name}: the app would reject the pack."
    return None


def sign_if_key(pack: Path, log=print, target: Path | None = None) -> None:
    """After export: sign if the local key exists. If it is missing for the app's pack, that is an
    error: the files are then changed, the old signature no longer matches, and the app would have no films."""
    if DEFAULT_KEY.exists():
        sign(pack, DEFAULT_KEY)
        log(f"Signed: {pack}")
    elif Path(target or pack).resolve() == APP_PACK.resolve():
        raise RuntimeError(f"App pack changed but not signed (no key under {DEFAULT_KEY}); "
                           "the app does not load it that way. Copy the key from the main checkout and export again.")
    else:
        log(f"Not signed (no key under {DEFAULT_KEY}): the app does not load this pack.")
