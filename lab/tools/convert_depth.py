"""Depth model for the app: Depth Anything V2 Small (Apache-2.0) to TFLite (docs/35 §5.2, docs/36 C11).

Sources (not in the repo, under lab/cache/dav2/):
  - Model code: https://github.com/DepthAnything/Depth-Anything-V2 (Apache-2.0) → lab/cache/dav2/src
  - Weights:    https://huggingface.co/depth-anything/Depth-Anything-V2-Small, depth_anything_v2_vits.pth
                 (99 218 434 bytes, SHA-256 715fade13be8f229f8a70cc02066f656f2423a59effd0579197bbf57860e1378)
Tools: own environment lab/cache/convert-venv (torch, litert-torch, ai-edge-quantizer).

Output: lab/out/models/depth_anything_v2_small.tflite (not in the repo and not in the APK; as a download on GitHub, docs/37)
  Input [1, H, W, 3] float32, RGB, ImageNet-normalized; output [1, H, W] inverse depth (larger = nearer).
  Weights dynamically quantized to int8 (activations float), about a quarter of the size.

Usage (from lab/): cache/convert-venv/bin/python -I tools/convert_depth.py [--size 518]
"""
import argparse
import hashlib
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
LAB = os.path.dirname(HERE)
ROOT = os.path.dirname(LAB)
SRC = os.path.join(LAB, "cache", "dav2", "src")
WEIGHTS = os.path.join(LAB, "cache", "dav2", "depth_anything_v2_vits.pth")
WEIGHTS_SHA = "715fade13be8f229f8a70cc02066f656f2423a59effd0579197bbf57860e1378"
OUT = os.path.join(LAB, "out", "models", "depth_anything_v2_small.tflite")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--size", type=int, default=518, help="edge length of the input (multiple of 14)")
    args = ap.parse_args()
    assert args.size % 14 == 0, "size must be a multiple of 14"
    sha = hashlib.sha256(open(WEIGHTS, "rb").read()).hexdigest()
    assert sha == WEIGHTS_SHA, f"weights differ: {sha}"

    sys.path.insert(0, SRC)
    import torch
    import litert_torch
    from depth_anything_v2.dpt import DepthAnythingV2

    model = DepthAnythingV2(encoder="vits", features=64, out_channels=[48, 96, 192, 384])
    model.load_state_dict(torch.load(WEIGHTS, map_location="cpu"))
    model.eval()

    class Nhwc(torch.nn.Module):
        """Input like in the app (NHWC), internally NCHW."""
        def __init__(self, m):
            super().__init__()
            self.m = m

        def forward(self, x):
            return self.m(x.permute(0, 3, 1, 2))

    wrapped = Nhwc(model).eval()
    sample = (torch.randn(1, args.size, args.size, 3),)
    with torch.no_grad():
        ref = wrapped(*sample).numpy()
    edge = litert_torch.convert(wrapped, sample)
    tmp = OUT + ".float.tflite"
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    edge.export(tmp)
    got = edge(*sample)
    err = float(abs(got - ref).max() / (abs(ref).max() + 1e-9))
    print(f"float: {os.path.getsize(tmp) / 1e6:.1f} MB, rel. error {err:.2e}")

    from ai_edge_quantizer import quantizer, recipe
    qt = quantizer.Quantizer(tmp)
    qt.load_quantization_recipe(recipe.dynamic_wi8_afp32())
    qt.quantize().export_model(OUT, overwrite=True)
    os.remove(tmp)
    print(f"int8 weights: {os.path.getsize(OUT) / 1e6:.1f} MB → {os.path.relpath(OUT, ROOT)}")


if __name__ == "__main__":
    main()
