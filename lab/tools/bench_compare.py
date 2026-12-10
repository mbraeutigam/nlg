"""Compare two runs of the engine benchmarks (bench_* in engine/tests/bench.cpp, docs/12 §6).

Save the output of each run, e.g. `bash engine/run_tests.sh bench_ > before.txt`, change the code, run again into
after.txt, then: python tools/bench_compare.py before.txt after.txt

Per case it prints ms_med before and after with the change in percent, peak_mb before and after, and whether the
output hash is the same. The exit code is 1 when a hash differs (pixels changed). With --allow-pixels it is not; then
prove the change with the golden and parity tests. A case that is only in one file is listed as missing.
Only the ratio on the same machine counts (the emulator runs Vulkan on the Mac host).
"""

from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path

BENCH = re.compile(r"^BENCH name=(\S+) n=(\d+) ms_min=(\S+) ms_med=(\S+) ms_max=(\S+) peak_mb=(\S+) hash=(\S+)")


def read_bench(path: Path) -> dict[str, dict]:
    out = {}
    for line in path.read_text(encoding="utf-8", errors="replace").splitlines():
        if m := BENCH.match(line.strip()):
            out[m[1]] = {"n": int(m[2]), "ms_med": float(m[4]), "ms_min": float(m[3]), "ms_max": float(m[5]),
                         "peak_mb": float(m[6]), "hash": m[7]}
    return out


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("before", type=Path)
    ap.add_argument("after", type=Path)
    ap.add_argument("--allow-pixels", action="store_true", help="a different hash is not an error")
    args = ap.parse_args()
    a, b = read_bench(args.before), read_bench(args.after)
    if not a or not b:
        print("bench_compare: no BENCH lines in", args.before if not a else args.after)
        return 1
    differ = False
    print(f"{'case':<24} {'ms_med before':>13} {'after':>9} {'change':>8}  {'peak_mb':>8} {'after':>6}  hash")
    for name in sorted(set(a) | set(b)):
        if name not in a or name not in b:
            print(f"{name:<24} missing in {'before' if name not in a else 'after'}")
            continue
        x, y = a[name], b[name]
        change = 100.0 * (y["ms_med"] - x["ms_med"]) / x["ms_med"] if x["ms_med"] > 0 else 0.0
        if "nondet" in (x["hash"], y["hash"]):
            same = "nondet (compare by ΔE)"
        elif x["hash"] == y["hash"]:
            same = "same"
        else:
            same = "DIFFERENT"
            differ = True
        print(f"{name:<24} {x['ms_med']:>13.2f} {y['ms_med']:>9.2f} {change:>+7.1f}%  {x['peak_mb']:>8.0f} "
              f"{y['peak_mb']:>6.0f}  {same}")
    if differ and not args.allow_pixels:
        print("bench_compare: output hash differs; run the golden and parity tests, then use --allow-pixels")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
