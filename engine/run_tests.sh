#!/usr/bin/env bash
# Build the native engine tests and run them on a device or emulator (macOS: arm64-v8a, Windows: x86_64; NLG_ABI changes that).
# Several devices: set ANDROID_SERIAL.
# Arguments filter by test name, e.g. `bash engine/run_tests.sh develop_memory`. NLG_THREADS=n limits the threads of the CPU development.
# NLG_GOLDEN_RECORD=1 re-records the golden images (filter golden_pipeline) and stores them under lab/out/golden.
# NLG_GOLDEN_RECORD=new records only missing golden images, compares the existing ones and leaves them unchanged.
# NLG_REFPHOTOS=<lab/private/realworld> uploads the reference photos for the test reference_photos (private, not
# checked in); NLG_REFPHOTOS_RECORD=1 records them and stores them under lab/out/refphotos.
# Recording (NLG_GOLDEN_RECORD=1, NLG_REFPHOTOS_RECORD=1) needs a clean git tree, unless NLG_GOLDEN_FORCE=1; the
# script writes BASELINE.txt (commit, dirty flag, device, date) into the recorded folder (docs/12 §6).
# NLG_STRICT=1 (default): a test that skips for missing data or hardware fails the run; NLG_STRICT=0 allows skips.
# Paths as in local.properties (docs/12 §2); overridable via environment, the lab Python via NLG_PY.
set -euo pipefail
cd "$(dirname "$0")/.."
# Tools per operating system: macOS (main machine since 2026-11-07) with the Android SDK under ~/Library, otherwise Windows
case "$(uname -s)" in
  Darwin)
    SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
    NDK="${NLG_NDK:-$SDK/ndk/30.0.16248370}"
    CMAKE_BIN="${NLG_CMAKE_BIN:-$SDK/cmake/4.1.2/bin}"
    ABI="${NLG_ABI:-arm64-v8a}"   # Pixel and arm64 emulator
    ADB="${ADB:-$SDK/platform-tools/adb}"
    EXE=""
    PY="${NLG_PY:-.venv/bin/python}"   # relative to lab/ or absolute
    ;;
  *)
    NDK="${NLG_NDK:-D:/Programme/Android/ndk/30.0.16248370}"
    CMAKE_BIN="${NLG_CMAKE_BIN:-D:/Programme/CMake/3.31.12/bin}"
    ABI="${NLG_ABI:-x86_64}"
    ADB="${ADB:-$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe}"
    EXE=".exe"
    PY="${NLG_PY:-.venv/Scripts/python.exe}"
    ;;
esac
# Re-recording replaces the references with the current output: only from a clean tree, so the commit names them
if { [ "${NLG_GOLDEN_RECORD:-}" = 1 ] || [ "${NLG_REFPHOTOS_RECORD:-}" = 1 ]; } && \
   [ -n "$(git status --porcelain)" ] && [ "${NLG_GOLDEN_FORCE:-}" != 1 ]; then
  echo "run_tests.sh: recording needs a clean git tree (commit first, or set NLG_GOLDEN_FORCE=1)." >&2
  exit 1
fi
# A full recording replaces lab/out/golden: it must run all golden groups (filter golden_pipeline), not one of them
if [ "${NLG_GOLDEN_RECORD:-}" = 1 ] && [ "$*" != golden_pipeline ]; then
  echo "run_tests.sh: NLG_GOLDEN_RECORD=1 needs exactly the filter golden_pipeline (all golden groups)." >&2
  exit 1
fi
# Provenance line of a recording: commit, dirty flag, device, date, mode
baseline_line() {  # mode
  local dirty=""
  [ -n "$(git status --porcelain)" ] && dirty=" (dirty)"
  echo "commit $(git rev-parse --short HEAD)$dirty, device $("$ADB" shell getprop ro.product.model | tr -d '\r')" \
    "(${ANDROID_SERIAL:-default}), $(date '+%Y-%m-%d %H:%M'), $1"
}
export MSYS_NO_PATHCONV=1  # Git Bash must not rewrite device paths
SHA="shasum -a 256"
command -v shasum >/dev/null 2>&1 || SHA="sha256sum"

lab_py() {  # run the lab Python in lab/ (NLG_PY overrides the path)
  if ! (cd lab && command -v "$PY" >/dev/null 2>&1); then
    echo "run_tests.sh: lab Python is missing: $PY (relative to lab/). Create a venv in lab/ or set NLG_PY." >&2
    exit 1
  fi
  # PYTHONPATH on lab/ of this checkout: scripts under tools/ would otherwise find nlglab via the editable install
  # of the venv (in a worktree: lab code of the main checkout, R63)
  (cd lab && PYTHONUTF8=1 PYTHONPATH="$PWD${PYTHONPATH:+:$PYTHONPATH}" "$PY" "$@")
}
# Stamps of the reference groups: SHA-256 over the relevant lab sources. If the stamp is missing or differs,
# the group is regenerated (instead of comparing individual files via -nt).
src_hash() {  # paths relative to lab/ (files or directories, recursive) → hash over paths and contents
  (cd lab && find "$@" -type f ! -path '*/__pycache__/*' ! -name '*.pyc' ! -name '.DS_Store' -print0 \
    | LC_ALL=C sort -z | xargs -0 $SHA) | $SHA | cut -d' ' -f1
}
STAMPS=lab/out/.stamps
stale() { [ "$(cat "$STAMPS/$1" 2>/dev/null)" != "$2" ]; }  # group, hash
stamp() { mkdir -p "$STAMPS" && echo "$2" > "$STAMPS/$1"; }  # group, hash
LAB_SOURCES=(nlglab presets data pyproject.toml ../modules)  # ../modules: lab.py of the modules (repo root)
H_LAB="$(src_hash "${LAB_SOURCES[@]}")"
H_RAW="$(src_hash "${LAB_SOURCES[@]}" tools/make_raw_vectors.py)"
H_BOKEH="$(src_hash nlglab pyproject.toml tools/make_bokeh_ref.py)"

# NLG_SANITIZE=1: AddressSanitizer + UBSan build in its own folder, the ASan runtime of the NDK is pushed next to the binary
BUILD_DIR="build/engine-tests-$ABI"
SAN_ARGS=()
RUN_ENV=""
if [ "${NLG_SANITIZE:-}" = 1 ]; then
  BUILD_DIR="build/engine-tests-$ABI-asan"
  SAN_ARGS=(-DNLG_SANITIZE=ON)
  RUN_ENV="LD_LIBRARY_PATH=/data/local/tmp"
fi
"$CMAKE_BIN/cmake$EXE" -S engine -B "$BUILD_DIR" -G Ninja \
  -DCMAKE_MAKE_PROGRAM="$CMAKE_BIN/ninja$EXE" \
  -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI="$ABI" -DANDROID_PLATFORM=android-29 -DNLG_BUILD_TESTS=ON -DCMAKE_BUILD_TYPE=RelWithDebInfo \
  ${SAN_ARGS[@]+"${SAN_ARGS[@]}"} >/dev/null
"$CMAKE_BIN/cmake$EXE" --build "$BUILD_DIR"
"$ADB" push "$BUILD_DIR/nlg_engine_tests" /data/local/tmp/nlg_engine_tests >/dev/null
if [ "${NLG_SANITIZE:-}" = 1 ]; then
  case "$ABI" in
    arm64-v8a) SAN_ARCH=aarch64 ;;
    x86_64) SAN_ARCH=x86_64 ;;
    *) echo "run_tests.sh: NLG_SANITIZE does not support ABI $ABI" >&2; exit 1 ;;
  esac
  ASAN_RT="$(find "$NDK/toolchains/llvm/prebuilt" -name "libclang_rt.asan-$SAN_ARCH-android.so" | head -n 1)"
  if [ -z "$ASAN_RT" ]; then
    echo "run_tests.sh: libclang_rt.asan-$SAN_ARCH-android.so not found in the NDK ($NDK)" >&2
    exit 1
  fi
  "$ADB" push "$ASAN_RT" /data/local/tmp/ >/dev/null
fi

# Test data per source file of the selected tests: upload only the groups they need (an unfiltered run needs all,
# about 3.3 GB, more than the emulator has free). Groups: preview, pack_ref (full, with the lab results), preview_in,
# pack_ref_in (only tables, inputs and parity.json), packs, look_v1, raw, bokeh, golden, golden_in (the two golden
# images that tests outside golden_pipeline read). A test file that is not in the
# list gets all groups; a wrong mapping shows up as a SKIP or a failed test.
TEST_FILES="$("$ADB" shell "/data/local/tmp/nlg_engine_tests --list $*" | tr -d '\r' | awk '/^LIST /{print $3}' | sort -u)"
NEED=" "
for f in $TEST_FILES; do
  case "$f" in
    test_film_pass.cpp) NEED+="preview pack_ref packs golden_in " ;;
    test_golden.cpp) NEED+="preview_in pack_ref_in packs look_v1 golden " ;;
    test_lens.cpp) NEED+="preview_in pack_ref_in golden_in " ;;
    test_pack.cpp | test_strength.cpp) NEED+="packs pack_ref_in " ;;
    test_preview_tables.cpp) NEED+="preview " ;;
    test_bake_cache.cpp) NEED+="packs " ;;
    test_develop.cpp | test_output.cpp) NEED+="raw packs " ;;
    test_raw.cpp | test_stack.cpp) NEED+="raw " ;;
    test_bokeh.cpp) NEED+="bokeh " ;;
    test_viewfinder_frame.cpp) NEED+="pack_ref_in " ;;
    bench.cpp) NEED+="raw packs preview_in pack_ref_in bokeh " ;;
    test_film_settings.cpp | test_crypto.cpp | test_viewfinder.cpp | test_metering.cpp | test_camera_calib.cpp | \
    test_frame_diag.cpp | test_vulkan.cpp | test_parallel.cpp | test_reference_photos.cpp) ;;
    *) NEED+="preview pack_ref packs look_v1 raw bokeh golden " ;;
  esac
done
need() { [[ "$NEED" == *" $1 "* ]]; }
# Upload a lab folder: whole, or for the "_in" groups without the lab results (parity/expected_*, shader_*)
push_group() {  # folder under lab/out, group name
  local name="$1" group="$2"
  if need "$group"; then
    "$ADB" push "lab/out/$name" /data/local/tmp/nlg_data/ >/dev/null
  elif need "${group}_in"; then
    rm -rf "lab/out/.push/$name" && mkdir -p lab/out/.push
    rsync -a --exclude 'expected_*' --exclude 'shader_*' "lab/out/$name/" "lab/out/.push/$name/"
    "$ADB" push "lab/out/.push/$name" /data/local/tmp/nlg_data/ >/dev/null
  fi
}
echo "run_tests.sh: test data: $(printf '%s\n' $NEED | sort -u | xargs)"
# Remove the test data on exit, also after an error: a full emulator no longer lets the app be installed, and Gradle
# still reports the device tests as successful (0 tests). It is uploaded again on the next run.
trap '"$ADB" shell "rm -rf /data/local/tmp/nlg_data" || true' EXIT

# Preview tables and parity vectors from the lab (docs/12 M2), re-export if needed:
# scan (warm400), print copy (cinemanight400), slide (teal100), B&W paper (bwneutral400 on baryta)
"$ADB" shell "rm -rf /data/local/tmp/nlg_data && mkdir -p /data/local/tmp/nlg_data"  # also leftovers of an aborted run
PREVIEW_STALE=""
stale preview "$H_LAB" && PREVIEW_STALE=1
export_set() {  # name, film, output (empty = default), light
  local data="lab/out/preview/$1"
  if [ -n "$PREVIEW_STALE" ] || [ ! -f "$data/parity/parity.json" ]; then
    rm -rf "$data"
    local out_args=()
    [ -n "$3" ] && out_args=(--output "$3")
    lab_py -m nlglab preview-export --film "$2" ${out_args[@]+"${out_args[@]}"} \
      --illuminant "$4" --parity -o "out/preview/$1" >/dev/null
  fi
}
export_set warm400 warm400 "" D55
export_set cinemanight400 cinemanight400 "" 3200K
export_set teal100 teal100 "" D55
export_set bwneutral400_baryt bwneutral400 baryta-glossy D55
export_set standard standard "" 3200K
stamp preview "$H_LAB"
if need preview || need preview_in; then
  rm -rf lab/out/.push/preview && mkdir -p lab/out/.push/preview
  for set in warm400 cinemanight400 teal100 bwneutral400_baryt standard; do
    if need preview; then
      "$ADB" push "lab/out/preview/$set" /data/local/tmp/nlg_data/ >/dev/null
    else
      rsync -a --exclude 'expected_*' --exclude 'shader_*' "lab/out/preview/$set/" "lab/out/.push/preview/$set/"
      "$ADB" push "lab/out/.push/preview/$set" /data/local/tmp/nlg_data/ >/dev/null
    fi
  done
fi
# Preset packs and reference of the baking on the device (docs/12 §5)
# Packs and bake references (pack_ref, mod_ref) form one group: on a new stamp rebuild both
if ! grep -q farbtreu lab/out/packs/index.json 2>/dev/null || stale packs "$H_LAB"; then  # missing or stale
  rm -rf lab/out/packs lab/out/pack_ref
  lab_py -m nlglab pack-export \
    --films warm400,cinemanight400,teal100,bwneutral400,standard -o out/packs >/dev/null
fi
# Schema and preset values (docs/12 M5) are missing in older packs: add them without recomputing the data
if [ ! -f lab/out/packs/schema.json ]; then
  lab_py -m nlglab pack-schema --pack out/packs >/dev/null
fi
# Signature (docs/01 §9): the engine loads only signed packs; the key exists only locally (lab/keys)
if [ ! -f lab/out/packs/signature.json ] || [ lab/out/packs/creative.json -nt lab/out/packs/signature.json ]; then
  lab_py -m nlglab pack-sign --pack out/packs >/dev/null
fi
pack_ref() {  # name, film, output, color temperature, filters (comma-separated), aging, "cross", further arguments …
  local ref="lab/out/pack_ref/$1"
  if [ ! -f "$ref/manifest.json" ]; then
    # Bake into a temporary folder: an aborted bake must not leave a half-written folder that counts as done
    local cross_args=()
    [ "${7:-}" = cross ] && cross_args=(--cross)
    rm -rf "$ref" "$ref.tmp"
    lab_py -m nlglab pack-bake --pack out/packs --film "$2" \
      --output "$3" --cct "$4" --filters "${5:-}" --aging "${6:-}" ${cross_args[@]+"${cross_args[@]}"} "${@:8}" -o "out/pack_ref/$1.tmp" >/dev/null
    mv "$ref.tmp" "$ref"
  fi
}
pack_ref warm400_neutral warm400 neutral 5503
pack_ref cinemanight400_cinema cinemanight400 cinema 3200
pack_ref teal100_lighttable teal100 lighttable 5503
pack_ref bwneutral400_baryt bwneutral400 baryta-glossy 5503
pack_ref warm400_abzug warm400 print-glossy 5503
pack_ref standard_farbtreu standard farbtreu 3200
pack_ref standard_farbtreu_kalt standard farbtreu 7500
pack_ref bwneutral400_rot bwneutral400 neutral 5503 rot
pack_ref warm400_warm_nd warm400 neutral 5503 warm112,grau-nd8
pack_ref warm400_didym warm400 neutral 5503 didym
pack_ref warm400_zimmer10 warm400 neutral 5503 "" zimmer10
pack_ref teal100_dachboden20 teal100 lighttable 5503 "" dachboden20
pack_ref cinemanight400_gruen_alt cinemanight400 cinema 3200 gruen handschuhfach3
pack_ref teal100_cross_scan teal100 neutral 5503 "" "" cross
pack_ref teal100_cross_cinema teal100 cinema 5503 "" "" cross
pack_ref warm400_cross_alt warm400 lighttable 5503 "" zimmer10 cross
# Adjustments (docs/12 M5): baked values and groups from other films
pack_ref warm400_set warm400 neutral 5503 "" "" "" --set halation.radiusUm=260 --set halation.strength.red=0.05 \
  --set adjacency.amount.green=0.3 --set grain.animatePreview=false
pack_ref warm400_mix warm400 neutral 5503 "" "" "" --group-from grain=bwneutral400 --group-from sharpness=bwneutral400 \
  --set grain.sizeFactor=1.5
pack_ref bwneutral400_recip_mix bwneutral400 neutral 5503 "" "" "" --group-from reciprocity=teal100 \
  --set reciprocity.amount=1.5
pack_ref warm400_halo_cinema warm400 cinema 5503 "" "" "" --group-from halation=cinemanight400
pack_ref bwneutral400_color_grain bwneutral400 neutral 5503 "" "" "" --group-from grain=warm400
# Block value as a list (R46): one brush stroke in the recipe (no mod_ref, no golden image). The stroke lives only in
# the case pinsel_strich_backen of lab/tests/data/module_values_cases.json; test_pack.cpp reads it from there
# (pack_bake_dodge_strokes_from_recipe_matches_lab). If it changes, the reference is rebaked (stroke.json).
stroke=$(lab_py -c "import json; c = json.load(open('tests/data/module_values_cases.json', encoding='utf-8')); \
print(json.dumps(c['cases']['pinsel_strich_backen']['moduleValues']['dodge-burn.strokes']))")
if [ "$(cat lab/out/pack_ref/warm400_pinsel_strich/stroke.json 2>/dev/null)" != "$stroke" ]; then
  rm -rf lab/out/pack_ref/warm400_pinsel_strich
fi
pack_ref warm400_pinsel_strich warm400 neutral 5503 "" "" "" --modules pinsel --module-set "dodge-burn.strokes=$stroke"
printf '%s' "$stroke" > lab/out/pack_ref/warm400_pinsel_strich/stroke.json
# Creative blocks in the viewfinder (docs/13 §7): baking and parity of the film chain
mod_ref() {  # name, film, output, color temperature, block, further arguments …
  pack_ref "$1" "$2" "$3" "$4" "" "" "" --modules "$5" --parity "${@:6}"
}
# Bake sets of the modules (module.yaml parity.sets, generated by lab/tools/gen_modules.py): per line name, film, output,
# color temperature, block and the block values <pack-key>=<value> separated by spaces (or none).
# The list comes in via file descriptor 3, mod_ref gets /dev/null as stdin: so no command in the loop
# (Python, adb) can read the remaining lines of the list.
while IFS=$'\t' read -r -u 3 name film output cct select rest; do
  mod_ref "$name" "$film" "$output" "$cct" "$select" ${rest:+$(printf -- '--module-set %s ' $rest)} </dev/null
done 3< engine/tests/gen/module_parity_sets.tsv
stamp packs "$H_LAB"
# Block values of all kinds (R46): shared cases and their resolution in the lab (pack_module_values_all_kinds_match_lab)
lab_py -c "from nlglab.module_bake import write_resolved_cases as w; from nlglab.pack_bake import Pack; \
from pathlib import Path; w(Pack(Path('out/packs')), 'tests/data/module_values_cases.json', \
'out/pack_ref/module_values/resolved.json')"
need packs && "$ADB" push lab/out/packs /data/local/tmp/nlg_data/ >/dev/null
push_group pack_ref pack_ref
# Resolved inputs of the legacy files before recipe format /3 (golden group look_files, Plan 4a task 1)
if need look_v1; then
  "$ADB" shell "mkdir -p /data/local/tmp/nlg_data/look_v1"
  "$ADB" push core/media/src/test/resources/look_v1/expected/*.resolved.json /data/local/tmp/nlg_data/look_v1/ >/dev/null
fi
# Raw stage and development (docs/04 §3, 12 M3): synthetic DNGs and lab reference (needs the packs)
if stale raw "$H_RAW" || [ ! -f lab/out/raw_ref/rggb_d65/develop_warm400_neutral.bin ] || \
   { [ -f lab/data/test/emulator_raw.dng ] && [ ! -f lab/out/raw_ref/emulator/proxy_0.bin ]; } || \
   [ ! -f lab/out/raw_ref/opcodes_d65/xyz.bin ] || [ ! -f lab/out/raw_ref/noisy_iso3200/xyz.bin ] || \
   [ ! -f lab/out/raw_ref/night_dark/xyz.bin ] || [ ! -f lab/out/raw_ref/night_dusk/xyz.bin ] || \
   [ ! -f lab/out/raw_ref/night_hot/xyz.bin ] || [ ! -f lab/out/raw_ref/noisy_large/xyz.bin ] || \
   [ ! -f lab/out/raw_ref/ljpeg_strip/xyz.bin ] || [ ! -f lab/out/raw_ref/burst_5/xyz.bin ] || \
   [ ! -f lab/out/raw_ref/lossy_444_crop/xyz.bin ] || [ ! -f lab/out/raw_ref/bracket_short/xyz.bin ]; then
  lab_py tools/make_raw_vectors.py -o out/raw_ref --pack out/packs >/dev/null
  stamp raw "$H_RAW"
fi
# Large captures (12 MP, 50 MP) for the memory measurement of the development (docs/12 M3) and the benchmarks
if [ ! -f lab/out/raw_ref/large_12mp/input.dng ] || [ ! -f lab/out/raw_ref/large_50mp/info.json ]; then
  lab_py tools/make_raw_vectors.py -o out/raw_ref --large >/dev/null
fi
need raw && "$ADB" push lab/out/raw_ref /data/local/tmp/nlg_data/ >/dev/null
# Bokeh from the depth map (docs/35 K6): scene, depth map and result of the lab model
if stale bokeh "$H_BOKEH" || [ ! -f lab/out/bokeh_ref/meta.json ]; then
  lab_py tools/make_bokeh_ref.py -o out/bokeh_ref >/dev/null
  stamp bokeh "$H_BOKEH"
fi
need bokeh && "$ADB" push lab/out/bokeh_ref /data/local/tmp/nlg_data/ >/dev/null
# Golden images of the film chain (test golden_pipeline): NLG_GOLDEN_RECORD=1 records them and fetches them to
# lab/out/golden, otherwise the local store is uploaded for comparison (if present). NLG_GOLDEN_RECORD=new uploads
# them likewise, deletes nothing and fetches the folder with newly recorded images back as with =1.
GOLDEN_RECORD="${NLG_GOLDEN_RECORD:-}"
if [ "$GOLDEN_RECORD" = 1 ]; then
  "$ADB" shell "rm -rf /data/local/tmp/nlg_data/golden && mkdir -p /data/local/tmp/nlg_data/golden"
elif [ -d lab/out/golden ] && need golden; then
  "$ADB" push lab/out/golden /data/local/tmp/nlg_data/ >/dev/null
elif [ -d lab/out/golden ] && need golden_in; then
  "$ADB" shell "mkdir -p /data/local/tmp/nlg_data/golden"
  for f in warm400_defaults.bin warm400_doppel_creative.bin; do
    if [ -f "lab/out/golden/$f" ]; then "$ADB" push "lab/out/golden/$f" /data/local/tmp/nlg_data/golden/ >/dev/null; fi
  done
elif [ "$GOLDEN_RECORD" = new ]; then
  "$ADB" shell "mkdir -p /data/local/tmp/nlg_data/golden"
fi
# Reference photos (Plan 5b, task 10; test reference_photos): NLG_REFPHOTOS is the private folder
# lab/private/realworld. Only the two reference captures (Ast, Kirche per INDEX.md), the app's pack of this revision
# and the block selection are uploaded. NLG_REFPHOTOS_RECORD=1 records the images and fetches them to
# lab/out/refphotos, otherwise that store is uploaded for comparison. The block selection (per selectable module the first
# variant, otherwise the module ID, on film and output of its first matching bake set) is written by this revision to
# lab/out/refphotos_modules.txt; NLG_REFPHOTOS_MODULES takes the file of another revision instead.
REFPHOTOS_RECORD="${NLG_REFPHOTOS_RECORD:-}"
if [ -n "${NLG_REFPHOTOS:-}" ]; then
  RP=/data/local/tmp/nlg_data/refphotos
  RP_OUT=/data/local/tmp/nlg_data/refphotos_out
  "$ADB" shell "rm -rf $RP $RP_OUT && mkdir -p $RP" >/dev/null
  "$ADB" push "$NLG_REFPHOTOS/2026-11-11_ast/nlg-raw/NLG_20261111_153519_557.dng" "$RP/ast.dng" >/dev/null
  "$ADB" push "$NLG_REFPHOTOS/2026-11-12_nacht/nlg-raw/NLG_20261112_205022_770.dng" "$RP/kirche.dng" >/dev/null
  "$ADB" push core/presets/src/main/assets/packs "$RP/pack" >/dev/null
  REFPHOTOS_MODULES="${NLG_REFPHOTOS_MODULES:-}"
  if [ -z "$REFPHOTOS_MODULES" ]; then
    mkdir -p lab/out
    REFPHOTOS_MODULES=lab/out/refphotos_modules.txt
    lab_py -c "
from pathlib import Path
from nlglab.modules_schema import load_modules
for m in load_modules(Path('../modules')):
    if m.selectable and not m.lab_only:
        v = m.variants[0] if m.variants else m.id
        s = next((s for s in m.parity.sets if s.select == v), m.parity.sets[0] if m.parity.sets else None)
        print(m.id, v, s.film if s else 'standard', s.output if s else 'farbtreu')" > "$REFPHOTOS_MODULES"
  fi
  "$ADB" push "$REFPHOTOS_MODULES" "$RP/modules.txt" >/dev/null
  if [ "$REFPHOTOS_RECORD" = 1 ]; then
    "$ADB" shell "mkdir -p $RP_OUT"
  elif [ -d lab/out/refphotos ]; then
    "$ADB" push lab/out/refphotos "$RP_OUT" >/dev/null
  fi
fi
status=0
"$ADB" shell "chmod 755 /data/local/tmp/nlg_engine_tests && $RUN_ENV NLG_STRICT=${NLG_STRICT:-1} NLG_THREADS=${NLG_THREADS:-} NLG_GOLDEN_RECORD=$GOLDEN_RECORD NLG_REFPHOTOS_RECORD=$REFPHOTOS_RECORD /data/local/tmp/nlg_engine_tests $*" || status=$?  # arguments: filter by test name
# Fetch the capture before cleaning up: first into a temporary folder, replace lab/out/golden only after a successful run
# (otherwise a failure or a filter without matches would leave an empty or half-filled folder)
if [ "$GOLDEN_RECORD" = 1 ] || [ "$GOLDEN_RECORD" = new ]; then
  if [ "$status" -eq 0 ]; then
    mkdir -p lab/out
    rm -rf lab/out/golden.new
    if "$ADB" pull /data/local/tmp/nlg_data/golden lab/out/golden.new >/dev/null && \
       [ -n "$(ls lab/out/golden.new 2>/dev/null)" ]; then
      if [ "$GOLDEN_RECORD" = 1 ]; then
        baseline_line "recorded all" > lab/out/golden.new/BASELINE.txt
      else
        baseline_line "recorded missing only" >> lab/out/golden.new/BASELINE.txt
      fi
      rm -rf lab/out/golden
      mv lab/out/golden.new lab/out/golden
    else
      echo "run_tests.sh: golden images not fetched, lab/out/golden remains unchanged." >&2
      rm -rf lab/out/golden.new
      status=1
    fi
  else
    echo "run_tests.sh: run failed, lab/out/golden remains unchanged." >&2
  fi
fi
# Capture of the reference photos as with golden: replace lab/out/refphotos only after a successful run
if [ -n "${NLG_REFPHOTOS:-}" ] && [ "$REFPHOTOS_RECORD" = 1 ]; then
  if [ "$status" -eq 0 ]; then
    rm -rf lab/out/refphotos.new
    if "$ADB" pull "$RP_OUT" lab/out/refphotos.new >/dev/null && [ -n "$(ls lab/out/refphotos.new 2>/dev/null)" ]; then
      baseline_line "recorded all" > lab/out/refphotos.new/BASELINE.txt
      rm -rf lab/out/refphotos
      mv lab/out/refphotos.new lab/out/refphotos
    else
      echo "run_tests.sh: reference photos not fetched, lab/out/refphotos remains unchanged." >&2
      rm -rf lab/out/refphotos.new
      status=1
    fi
  else
    echo "run_tests.sh: run failed, lab/out/refphotos remains unchanged." >&2
  fi
fi
exit $status  # the EXIT trap removes the test data
