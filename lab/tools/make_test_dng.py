"""Test image for the device tests (docs/36 C5): central crop of an own Pixel capture as a small DNG.

Replaces the earlier emulator capture whose rights were unclear. The color tags (matrices, AsShotNeutral, illuminants)
and the orientation stay; opcodes (gain map) are dropped because they apply to the full image field.

Usage (from lab/): .venv/bin/python -I tools/make_test_dng.py <capture.dng> [-o data/test/pixel_raw.dng]
"""
import argparse
import sys
from pathlib import Path

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
from nlglab.sources.raw import read_dng, write_dng  # noqa: E402


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("dng", type=Path)
    ap.add_argument("-o", "--out", type=Path, default=Path("data/test/pixel_raw.dng"))
    ap.add_argument("--width", type=int, default=1280)
    ap.add_argument("--height", type=int, default=960)
    args = ap.parse_args()
    img = read_dng(args.dng)
    cfa = img.cfa
    h, w = cfa.shape
    # Landscape orientation of the sensor; the crop starts at even coordinates so that the Bayer pattern stays the same
    ch, cw = min(args.height, h), min(args.width, w)
    y0, x0 = ((h - ch) // 2) & ~1, ((w - cw) // 2) & ~1
    crop = np.round(np.clip(cfa[y0:y0 + ch, x0:x0 + cw], 0, 1) * 65535).astype(np.uint16)
    t = img.tags
    order = {0: "R", 1: "G", 2: "B"}
    pattern = tuple(int(v) for v in img.pattern.ravel())
    write_dng(args.out, crop, pattern=pattern, black=(0, 0, 0, 0), white=65535,
              color_matrix1=t[50721], color_matrix2=t.get(50722), illuminant1=int(t.get(50778, [17])[0]),
              illuminant2=int(t.get(50779, [21])[0]), neutral=tuple(t[50728]), forward_matrix1=t.get(50964),
              orientation=img.orientation, compression=7)
    print(f"{args.out}: {cw}×{ch} from {w}×{h} (from {x0},{y0}), pattern {''.join(order[p] for p in pattern)}, "
          f"{args.out.stat().st_size / 1e6:.2f} MB")


if __name__ == "__main__":
    main()
