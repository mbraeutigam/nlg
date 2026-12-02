"""Module documentation (Plan 5b, task 8): The guide "Writing a Module" (docs/46 §7) and modules/README.md
name only paths that exist, list the generated files like the generator and carry no finished carry-overs
anymore; the technical documents refer to docs/46."""
import importlib.util
import re
import subprocess
from functools import cache
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
DOC46 = REPO / "docs" / "46-module.md"
README = REPO / "modules" / "README.md"
GEN = REPO / "lab" / "tools" / "gen_modules.py"

# Chapter of the guide and location of the list of generated files (§7 item 12): a code block with the language tag
# generated-paths, one path per line in the order of generated_paths(), under the heading "### 7.12 …"
GUIDE_HEADING = "## 7. Writing a Module"
DONE_HEADING = "### 7.12 "
PATHS_FENCE = "```generated-paths"

# File extensions by which a word in backticks counts as a path (dots in Python names like nlglab.modkit do not count)
PATH_SUFFIXES = (".yaml", ".yml", ".glsl", ".frag", ".vert", ".comp", ".h", ".hpp", ".cpp", ".inc", ".py", ".kt",
                 ".kts", ".md", ".json", ".tsv", ".sh", ".txt", ".xml", ".spv")
# Not checked in, but named in commands of the guide
NOT_IN_REPO = (".venv", "lab/keys")
# Parts of a module folder that no module has today (own card, Plan 5b, task 7)
OPTIONAL_MODULE_PARTS = {"ui", "modules/*/ui"}
_PATHLIKE = re.compile(r"[\w.\-*/{},]+")


def _gen():
    spec = importlib.util.spec_from_file_location("gen_modules", GEN)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def _guide() -> str:
    """docs/46 §7 up to the next second-level heading."""
    text = DOC46.read_text(encoding="utf-8")
    assert GUIDE_HEADING in text, f"docs/46 has no section \"{GUIDE_HEADING}\""
    sec = text[text.index(GUIDE_HEADING) + len(GUIDE_HEADING):]
    nxt = re.search(r"^## ", sec, re.M)
    return sec[:nxt.start()] if nxt else sec


@cache
def _repo_basenames() -> frozenset[str]:
    out = subprocess.run(["git", "ls-files", "--cached", "--others", "--exclude-standard"], cwd=REPO,
                         capture_output=True, text=True, check=True).stdout
    return frozenset(Path(p).name for p in out.splitlines())


def _expand(word: str) -> list[str]:
    """Braces {a,b} resolved as in module_parity_sets.{h,tsv}, likewise the short form module_bake.h/.cpp."""
    m = re.fullmatch(r"(.*/)?([^/]+)(\.\w+)/(\.\w+)", word)
    if m:
        head = (m.group(1) or "") + m.group(2)
        return [head + m.group(3), head + m.group(4)]
    m = re.search(r"\{([^{}]*)\}", word)
    if not m:
        return [word]
    return [x for alt in m.group(1).split(",") for x in _expand(word[:m.start()] + alt + word[m.end():])]


def _paths(text: str) -> list[str]:
    """Words in backticks that are paths: without spaces and placeholders (<id>), with / or a known extension.
    Not paths are bare extensions (.kt, *.frag), ellipses (core/lookui/.../gen/), numbers and format versions
    (nlg.recipe/3)."""
    found = []
    for word in re.findall(r"`([^`\n]+)`", text):
        if not _PATHLIKE.fullmatch(word) or "..." in word:
            continue  # commands, placeholders <id>, signatures, values
        for p in _expand(word):
            if "/" not in p and not p.endswith(PATH_SUFFIXES):
                continue
            if "/" not in p and (p.startswith((".", "*.")) or Path(p).stem == "*"):
                continue
            if any(x in p for x in NOT_IN_REPO) or re.fullmatch(r"[\d./]+", p) or re.search(r"/\d+$", p):
                continue
            found.append(p)
    return found


def _exists(p: str) -> bool:
    """From the repo root, from lab/ (commands run there) or in a module folder (prepass/, stage.glsl); a bare
    file name anywhere in the repo. * and ** are allowed."""
    p = p.removeprefix("./").rstrip("/")
    if not p:
        return False
    if p in OPTIONAL_MODULE_PARTS:
        return True
    if re.fullmatch(r"docs/\d\d", p):  # short form docs/46 for docs/46-module.md
        return any((REPO / "docs").glob(p.removeprefix("docs/") + "-*.md"))
    bases = [REPO, REPO / "lab", REPO / "modules", *[d for d in (REPO / "modules").iterdir() if d.is_dir()]]
    for base in bases:
        if any(base.glob(p)) if "*" in p else (base / p).exists():
            return True
    return "/" not in p and "*" not in p and p in _repo_basenames()


def test_docs_point_to_module_chapter():
    """The technical documents on stages and blocks refer to the chapter on modules."""
    for name in ("02-filmsimulation.md", "13-kreativ-bausteine.md", "33-neue-bausteine.md", "45-standardfilm.md"):
        assert "46-module.md" in (REPO / "docs" / name).read_text(encoding="utf-8"), name


def test_module_guide_paths_exist():
    """Every path in backticks in docs/46 §7 and in modules/README.md exists in the repo (placeholders excepted)."""
    missing = []
    for where, text in (("docs/46 §7", _guide()), ("modules/README.md", README.read_text(encoding="utf-8"))):
        missing += [f"{where}: {p}" for p in _paths(text) if not _exists(p)]
    assert not missing, "Paths missing in the repo:\n" + "\n".join(missing)


def test_module_guide_lists_generated_files():
    """§7.12 lists the generated files exactly like generated_paths(): a code block ```generated-paths, one path per
    line, same order."""
    guide = _guide()
    assert re.search(rf"^{re.escape(DONE_HEADING)}", guide, re.M), f"§7 has no heading \"{DONE_HEADING}…\""
    done = guide[re.search(rf"^{re.escape(DONE_HEADING)}", guide, re.M).end():]
    nxt = re.search(r"^#{1,3} ", done, re.M)
    done = done[:nxt.start()] if nxt else done
    assert done.count(PATHS_FENCE) == 1, f"§7.12 needs exactly one block {PATHS_FENCE}"
    block = done[done.index(PATHS_FENCE) + len(PATHS_FENCE):]
    block = block[block.index("\n") + 1:block.index("```")]
    listed = [ln.strip() for ln in block.splitlines() if ln.strip()]
    assert listed == [p.as_posix() for p in _gen().generated_paths()]


def test_module_guide_has_no_stale_plan_refs():
    """No carry-overs to Plan 5 or 5b anymore in docs/46: Finished items are struck, open ones are in §8 "Limits"
    with a reason. "until Plan 5a" as a retrospective remains allowed."""
    text = DOC46.read_text(encoding="utf-8")
    stale = [m.group(0) for m in re.finditer(r"(?:until|with) Plan 5(?:b|(?![\w]))", text)]
    assert not stale, f"stale plan references in docs/46: {stale}"
