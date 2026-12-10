"""Test vectors for the raw stage of the engine (engine/tests/test_raw.cpp): synthetic DNGs and the result of the
lab reference (nlglab/sources/raw.py).

Usage: python tools/make_raw_vectors.py [-o out/raw_ref]
One folder per case with input.dng, xyz.bin (float32, H × W × 3) and info.json.
"""

from __future__ import annotations

import argparse
import json
from pathlib import Path

import numpy as np

from nlglab.pack_bake import Pack, bake_from_pack
from nlglab.preview import PreviewRenderer
from nlglab.sources import chart, raw
from nlglab.spectral import cmfs, illuminant

# Development (docs/12 M3): per case these film × output pairs from the pack, grain off
DEVELOP = [("warm400", "neutral"), ("cinemanight400", "cinema"), ("teal100", "lighttable"), ("bwneutral400", "baryta-glossy")]

PROXY_SIZE = 640
PROXY_LOOKS = [
    {"film": "warm400", "output": "neutral", "cct": 0.0, "filters": [], "aging": None, "cross": False},
    {"film": "cinemanight400", "output": "cinema", "cct": 3200.0, "filters": ["warm112"], "aging": "zimmer10", "cross": False},
    {"film": "teal100", "output": "neutral", "cct": 0.0, "filters": [], "aging": None, "cross": True},
]

# XYZ → camera RGB for standard illuminant A (CM1) and D65 (CM2), plausible smartphone values
CM_A = np.array([[1.10, -0.40, -0.20], [-0.50, 1.40, 0.10], [-0.10, 0.25, 0.45]])
CM_D65 = np.array([[0.90, -0.25, -0.15], [-0.45, 1.35, 0.10], [-0.05, 0.20, 0.60]])


def _mosaic(cam: np.ndarray, pattern, black: int, white: int, rng) -> np.ndarray:
    h, w, _ = cam.shape
    pat = np.array(pattern).reshape(2, 2)
    yy, xx = np.mgrid[0:h, 0:w]
    v = np.take_along_axis(cam, pat[yy % 2, xx % 2][..., None], axis=2)[..., 0]
    v = v + rng.normal(0.0, 0.002, v.shape)  # some noise so that demosaicing sees edges and structure
    return np.round(black + np.clip(v, 0, 1) * (white - black)).astype(np.uint16)


def make_case(out: Path, name: str, cct: float, pattern, two_matrices: bool, gain: float, crop: bool, meter: str,
              pack: Pack | None = None):
    rng = np.random.default_rng(len(name))
    ill = illuminant(f"{cct:g}K")
    xyz, _boxes = chart.scene(ill)
    # The camera sees the light with the matrix that fits the color temperature (interpolation like in the DNG)
    cm = CM_A if (two_matrices and cct < 4500) else CM_D65
    cam = xyz @ cm.T
    cam = cam * (gain / cam.max())
    white_cam = cm @ (ill @ cmfs())
    neutral = white_cam / white_cam.max()
    h, w = cam.shape[:2]
    kw = {}
    if crop:  # margin of 4 or 6 pixels outside the ActiveArea, crop inside
        pad = np.zeros((h + 8, w + 12, 3))
        pad[4 : 4 + h, 6 : 6 + w] = cam
        cam = pad
        kw = {"active_area": (4, 6, 4 + h, 6 + w), "default_crop": (10, 8, w - 20, h - 16)}
    d = out / name
    d.mkdir(parents=True, exist_ok=True)
    args = {"color_matrix1": CM_A, "color_matrix2": CM_D65, "illuminant1": 17, "illuminant2": 21} if two_matrices \
        else {"color_matrix1": CM_D65, "illuminant1": 21}
    path = raw.write_dng(d / "input.dng", _mosaic(cam, pattern, 64, 1023, rng), pattern=pattern, neutral=neutral,
                         orientation=6 if crop else 1, **args, **kw)
    s = raw.develop_scene(raw.read_dng(path), meter=meter)
    s.xyz.astype("<f4").tofile(d / "xyz.bin")
    info = {"width": s.xyz.shape[1], "height": s.xyz.shape[0], "cct": s.cct, "meterScale": s.meter_scale,
            "clippedShare": s.clipped_share, "orientation": s.orientation, "meter": meter}
    if pack is not None:  # lab preview chain with the tables from the pack at the measured light
        for film, output in DEVELOP:
            tables = bake_from_pack(pack, film, output, s.cct)
            lin = PreviewRenderer(tables).render(s.xyz, settings={"grain.strength": 0.0})
            lin.astype("<f4").tofile(d / f"develop_{film}_{output}.bin")
        info["develop"] = [f"{f}/{o}" for f, o in DEVELOP]
    (d / "info.json").write_text(json.dumps(info, indent=2), encoding="utf-8")
    print(f"{name}: {info['width']}×{info['height']}, {s.cct:.0f} K, scale {s.meter_scale:.4f}, "
          f"{100 * s.clipped_share:.1f} % blown out")


def make_opcode_case(out: Path, name: str):
    """Opcodes like from Android and converters: defective pixels (list 1), lens shading per Bayer position (list 2),
    distortion with lateral chromatic aberration (list 3)."""
    from nlglab.sources import dng_opcodes as opc

    rng = np.random.default_rng(11)
    ill = illuminant("6504K")
    xyz, _boxes = chart.scene(ill)
    cam = xyz @ CM_D65.T
    cam = cam * (0.7 / cam.max())
    h, w = cam.shape[:2]
    pattern = (0, 1, 1, 2)
    v, u = np.mgrid[0:9, 0:13]
    r2 = ((v / 8 - 0.5) ** 2 + (u / 12 - 0.5) ** 2) / 0.5
    maps = {(py, px): 1.0 + (0.6 + 0.15 * py - 0.1 * px) * r2 for py in range(2) for px in range(2)}
    mosaic = _mosaic(cam, pattern, 64, 1023, rng).astype(float)
    yy, xx = np.mgrid[0:h, 0:w]
    for (py, px), g in maps.items():  # shading that the maps compensate again
        gm = opc.GainMap(py, px, h, w, 0, 1, 2, 2, (0, 0), (1 / 8, 1 / 12), g[..., None])
        sel = (yy % 2 == py) & (xx % 2 == px)
        mosaic[sel] = 64 + (mosaic[sel] - 64) / opc._map_value(gm, yy / h, xx / w, 0)[sel]
    mosaic = np.round(mosaic).astype(np.uint16)
    bad = [(15, 20), (40, 101), (100, 3)]
    for r, c in bad:
        mosaic[r, c] = 1023
    mosaic[60:63, 200:203] = 0
    l1 = opc.build_list([(opc.FIX_BAD_PIXELS_LIST, opc.bad_pixels_params(bad, [(60, 200, 63, 203)]))])
    l2 = opc.build_list([(opc.GAIN_MAP, opc.gain_map_params(g, top=py, left=px, bottom=h, right=w, row_pitch=2,
                                                            col_pitch=2)) for (py, px), g in maps.items()])
    warp = [[1.0, -0.04, 0.01, 0.0, 0.002, -0.001], [0.999, -0.04, 0.01, 0.0, 0.002, -0.001],
            [0.998, -0.039, 0.01, 0.0, 0.002, -0.001]]
    l3 = opc.build_list([(opc.WARP_RECTILINEAR, opc.warp_params(warp, (0.52, 0.48)))])
    white_cam = CM_D65 @ (ill @ cmfs())
    d = out / name
    d.mkdir(parents=True, exist_ok=True)
    path = raw.write_dng(d / "input.dng", mosaic, pattern=pattern, neutral=white_cam / white_cam.max(),
                         color_matrix1=CM_D65, illuminant1=21, opcodes={1: l1, 2: l2, 3: l3})
    r = raw.read_dng(path)
    assert not r.opcodes.notes, r.opcodes.notes
    s = raw.develop_scene(r)
    s.xyz.astype("<f4").tofile(d / "xyz.bin")
    info = {"width": s.xyz.shape[1], "height": s.xyz.shape[0], "cct": s.cct, "meterScale": s.meter_scale,
            "clippedShare": s.clipped_share, "orientation": s.orientation, "meter": "center"}
    (d / "info.json").write_text(json.dumps(info, indent=2), encoding="utf-8")
    print(f"{name}: {info['width']}×{info['height']}, opcodes 1–3")


def make_noise_case(out: Path, name: str, peak: float = 0.5, s: float = 6e-4, o: float = 4e-6, white: int = 1023,
                    hot: int = 0, scale: int = 1):
    """High sensitivity: Poisson-Gaussian noise per NoiseProfile (denoising, denoise.py). With a small peak
    a night capture results (median SNR below 2, night weight 1, rule 5c). hot: this many hot single pixels
    (rule 2a, raw.fix_hot_pixels) with random level (5 … 60 % of the white point) at random places in the image interior
    (distance ≥ 4 from the edge)."""
    rng = np.random.default_rng(12)
    ill = illuminant("5503K")
    xyz, _boxes = chart.scene(ill)
    if scale > 1:  # the scene is enlarged scale-fold in each direction (pixels repeated) so that a sample with q >= 2 becomes necessary
        xyz = np.repeat(np.repeat(xyz, scale, axis=0), scale, axis=1)
    cam = xyz @ CM_D65.T
    cam = cam * (peak / cam.max())
    noisy = np.maximum(cam + rng.normal(0.0, 1.0, cam.shape) * np.sqrt(s * cam + o), 0.0)
    white_cam = CM_D65 @ (ill @ cmfs())
    d = out / name
    d.mkdir(parents=True, exist_ok=True)
    mosaic = _mosaic(noisy, (0, 1, 1, 2), 64, white, rng)
    if hot:
        ys = rng.integers(4, mosaic.shape[0] - 4, hot)
        xs = rng.integers(4, mosaic.shape[1] - 4, hot)
        mosaic[ys, xs] = 64 + (rng.uniform(0.05, 0.6, hot) * (white - 64)).astype(mosaic.dtype)
    path = raw.write_dng(d / "input.dng", mosaic, pattern=(0, 1, 1, 2),
                         neutral=white_cam / white_cam.max(), color_matrix1=CM_D65, illuminant1=21,
                         white=white, noise_profile=[(s, o)] * 3)
    sc = raw.develop_scene(raw.read_dng(path))
    sc.xyz.astype("<f4").tofile(d / "xyz.bin")
    info = {"width": sc.xyz.shape[1], "height": sc.xyz.shape[0], "cct": sc.cct, "meterScale": sc.meter_scale,
            "clippedShare": sc.clipped_share, "orientation": sc.orientation, "meter": "center"}
    (d / "info.json").write_text(json.dumps(info, indent=2), encoding="utf-8")
    print(f"{name}: {info['width']}×{info['height']}, NoiseProfile S={s:g} O={o:g}")


def make_compressed_case(out: Path, name: str, tile, components: int, predictor: int, restart_rows: int = 0):
    """Lossless JPEG (ljpeg.py): the same mosaic uncompressed (plain.dng) and compressed (input.dng)."""
    rng = np.random.default_rng(13)
    ill = illuminant("6504K")
    xyz, _boxes = chart.scene(ill)
    cam = xyz @ CM_D65.T
    cam = cam * (0.9 / cam.max())
    mosaic = _mosaic(cam, (0, 1, 1, 2), 64, 1023, rng)
    white_cam = CM_D65 @ (ill @ cmfs())
    d = out / name
    d.mkdir(parents=True, exist_ok=True)
    kw = dict(pattern=(0, 1, 1, 2), neutral=white_cam / white_cam.max(), color_matrix1=CM_D65, illuminant1=21)
    raw.write_dng(d / "plain.dng", mosaic, **kw)
    path = raw.write_dng(d / "input.dng", mosaic, compression=7, tile=tile, ljpeg_components=components,
                         ljpeg_predictor=predictor, ljpeg_restart_rows=restart_rows, **kw)
    r = raw.read_dng(path)
    assert np.array_equal(r.cfa, raw.read_dng(d / "plain.dng").cfa)
    s = raw.develop_scene(r)
    s.xyz.astype("<f4").tofile(d / "xyz.bin")
    info = {"width": s.xyz.shape[1], "height": s.xyz.shape[0], "cct": s.cct, "meterScale": s.meter_scale,
            "clippedShare": s.clipped_share, "orientation": s.orientation, "meter": "center"}
    (d / "info.json").write_text(json.dumps(info, indent=2), encoding="utf-8")
    print(f"{name}: {info['width']}×{info['height']}, LJ92 {path.stat().st_size} instead of {(d / 'plain.dng').stat().st_size} bytes")


def lossy_scene():
    """Color chart as camera RGB, encoded in 8 bit with gamma 2.2, and the matching LinearizationTable."""
    ill = illuminant("6504K")
    xyz, _boxes = chart.scene(ill)
    cam = np.clip(xyz @ CM_D65.T, 0.0, None)
    cam = cam * (0.9 / cam.max())
    rgb8 = np.round(255.0 * cam ** (1 / 2.2)).astype(np.uint8)
    table = np.round(65535.0 * (np.arange(256) / 255.0) ** 2.2).astype(int)
    white_cam = CM_D65 @ (ill @ cmfs())
    return rgb8, table, white_cam / white_cam.max()


def make_lossy_case(out: Path, name: str, tile, subsampling: int, crop=None):
    """Lossy DNG (Compression 34892): LinearRaw as JPEG tiles with LinearizationTable."""
    rgb8, table, neutral = lossy_scene()
    d = out / name
    d.mkdir(parents=True, exist_ok=True)
    path = raw.write_dng_lossy(d / "input.dng", rgb8, linearization=table, color_matrix1=CM_D65, neutral=neutral,
                               tile=tile, subsampling=subsampling, default_crop=crop)
    s = raw.develop_scene(raw.read_dng(path))
    s.xyz.astype("<f4").tofile(d / "xyz.bin")
    info = {"width": s.xyz.shape[1], "height": s.xyz.shape[0], "cct": s.cct, "meterScale": s.meter_scale,
            "clippedShare": s.clipped_share, "orientation": s.orientation, "meter": "center"}
    (d / "info.json").write_text(json.dumps(info, indent=2), encoding="utf-8")
    print(f"{name}: {info['width']}×{info['height']}, lossy {path.stat().st_size} bytes")


def make_burst_case(out: Path, name: str, shifts=((0, 0), (2, -2), (-2, 4), (4, 2), (0, -4))):
    """Series for the burst merge (merge.py): five frames with camera shake, noise and a moving object in the
    last frame; input.dng is the DNG merged in the lab. Large shifts (up to 8 raw pixels) make the
    edge tiles read beyond the edge (Bayer phase when clamping)."""
    from nlglab.sources import dng_opcodes as opc
    from nlglab.sources import merge

    rng = np.random.default_rng(14)
    ill = illuminant("5503K")
    xyz, _boxes = chart.scene(ill)
    cam = xyz @ CM_D65.T
    cam = cam * (0.8 / cam.max())
    h, w = cam.shape[:2]
    ch, cw = (h - 16) // 2 * 2, (w - 16) // 2 * 2
    white_cam = CM_D65 @ (ill @ cmfs())
    s, o = 3e-4, 2e-6
    gm = opc.build_list([(opc.GAIN_MAP, opc.gain_map_params(1.0 + 0.2 * np.ones((3, 3)), bottom=ch, right=cw))])
    d = out / name
    d.mkdir(parents=True, exist_ok=True)
    paths = []
    for k, (dy, dx) in enumerate(shifts):
        c = cam[8 + dy : 8 + dy + ch, 8 + dx : 8 + dx + cw].copy()
        if k == 4:
            c[40:80, 60:110] = 0.75  # moving object
        noisy = np.maximum(c + rng.normal(0.0, 1.0, c.shape) * np.sqrt(s * c + o), 0.0)
        paths.append(raw.write_dng(d / f"frame{k}.dng", _mosaic(noisy, (0, 1, 1, 2), 64, 1023, rng),
                                   pattern=(0, 1, 1, 2), neutral=white_cam / white_cam.max(), color_matrix1=CM_D65,
                                   illuminant1=21, noise_profile=[(s, o)] * 3, opcodes={2: gm},
                                   default_crop=(2, 4, cw - 6, ch - 8)))
    res, _ = merge.merge_dngs(paths, 0, d / "input.dng")
    sc = raw.develop_scene(raw.read_dng(d / "input.dng"))
    sc.xyz.astype("<f4").tofile(d / "xyz.bin")
    info = {"width": sc.xyz.shape[1], "height": sc.xyz.shape[0], "cct": sc.cct, "meterScale": sc.meter_scale,
            "clippedShare": sc.clipped_share, "orientation": sc.orientation, "meter": "center", "frames": len(paths),
            "nEff": res.n_eff, "meanWeight": float(res.weights[1:].mean())}
    (d / "info.json").write_text(json.dumps(info, indent=2), encoding="utf-8")
    print(f"{name}: {len(paths)} frames, N_eff {res.n_eff:.2f}")


def make_bracket_case(out: Path, name: str, short_series: bool = False):
    """Exposure bracket for the HDR merge (hdr.py, docs/16): color chart with a window 2.5 stops above the white value,
    frames at 0, −2 and +2 EV with camera shake and a moving object in the long frame. short_series: M3, three
    equally exposed frames (series, merged in the lab) and a short one at −3 EV."""
    from nlglab.sources import hdr
    from nlglab.sources import merge

    rng = np.random.default_rng(21)
    ill = illuminant("5503K")
    xyz, _boxes = chart.scene(ill)
    cam = xyz @ CM_D65.T
    cam = cam * (0.7 / cam.max())
    h, w = cam.shape[:2]
    cam[: h // 3, w // 2 :] *= 2.0 ** 2.5  # window above the white value
    ch, cw = (h - 16) // 2 * 2, (w - 16) // 2 * 2
    white_cam = CM_D65 @ (ill @ cmfs())
    s, o = 3e-4, 2e-6
    d = out / name
    d.mkdir(parents=True, exist_ok=True)

    def frame(k: int, e: float, dy: int, dx: int, moving: bool = False) -> Path:
        c = cam[8 + dy : 8 + dy + ch, 8 + dx : 8 + dx + cw].copy() * e
        if moving:
            c[150:190, 40:90] = 0.35 * e  # moving object in the dark part
        noisy = c + rng.normal(0.0, 1.0, c.shape) * np.sqrt(s * np.maximum(c, 0.0) + o)
        return raw.write_dng(d / f"frame{k}.dng", _mosaic(np.clip(noisy, 0.0, 1.0), (0, 1, 1, 2), 64, 4095, rng),
                             pattern=(0, 1, 1, 2), white=4095, neutral=white_cam / white_cam.max(),
                             color_matrix1=CM_D65, illuminant1=21, noise_profile=[(s, o)] * 3,
                             default_crop=(2, 4, cw - 6, ch - 8))

    if short_series:
        series = [frame(k, 1.0, dy, dx) for k, (dy, dx) in enumerate([(0, 0), (2, -2), (-2, 2)])]
        merge.merge_dngs(series, 0, d / "series.dng")
        paths = [d / "series.dng", frame(3, 1.0 / 8, 2, 2)]
        exposures = [1.0, 1.0 / 8]
    else:
        paths = [frame(0, 1.0, 0, 0), frame(1, 0.25, 2, -2), frame(2, 4.0, -2, 2, moving=True)]
        exposures = [1.0, 0.25, 4.0]
    res = hdr.bracket_merge_dngs(paths, exposures, 0, d / "input.dng", blend_ref=short_series)
    sc = raw.develop_scene(raw.read_dng(d / "input.dng"))
    sc.xyz.astype("<f4").tofile(d / "xyz.bin")
    info = {"width": sc.xyz.shape[1], "height": sc.xyz.shape[0], "cct": sc.cct, "meterScale": sc.meter_scale,
            "clippedShare": sc.clipped_share, "orientation": sc.orientation, "meter": "center",
            "frames": [p.name for p in paths], "exposures": exposures, "blendRef": short_series,
            "nEff": res.result.n_eff, "scale": res.scale, "baselineEv": res.baseline_ev,
            "minGhost": float(res.result.ghost.min())}
    (d / "info.json").write_text(json.dumps(info, indent=2), encoding="utf-8")
    print(f"{name}: {len(paths)} frames, N_eff {res.result.n_eff:.2f}, scale {res.scale:.3f}, "
          f"BaselineExposure {res.baseline_ev:+.2f} EV")


def make_large_case(out: Path, name: str, width: int, height: int):
    """Large capture only for memory and time of development (12 M3): color chart scaled up, without reference."""
    rng = np.random.default_rng(7)
    ill = illuminant("5503K")
    xyz, _boxes = chart.scene(ill)
    cam = xyz @ CM_D65.T
    cam = cam * (0.8 / cam.max())
    yy = (np.arange(height) * cam.shape[0] // height)[:, None]
    xx = (np.arange(width) * cam.shape[1] // width)[None, :]
    big = cam[yy, xx]
    white_cam = CM_D65 @ (ill @ cmfs())
    d = out / name
    d.mkdir(parents=True, exist_ok=True)
    raw.write_dng(d / "input.dng", _mosaic(big, (0, 1, 1, 2), 64, 1023, rng), pattern=(0, 1, 1, 2),
                  neutral=white_cam / white_cam.max(), color_matrix1=CM_D65, illuminant1=21)
    (d / "info.json").write_text(json.dumps({"width": width, "height": height, "memoryOnly": True}), encoding="utf-8")
    print(f"{name}: {width}×{height} (memory and time only)")


def make_real_case(out: Path, name: str, dng: Path, pack: Pack | None):
    """Real capture (e.g. emulator camera via the app): raw stage and development like with the synthetic ones."""
    d = out / name
    d.mkdir(parents=True, exist_ok=True)
    (d / "input.dng").write_bytes(dng.read_bytes())
    s = raw.develop_scene(raw.read_dng(d / "input.dng"))
    s.xyz.astype("<f4").tofile(d / "xyz.bin")
    info = {"width": s.xyz.shape[1], "height": s.xyz.shape[0], "cct": s.cct, "meterScale": s.meter_scale,
            "clippedShare": s.clipped_share, "orientation": s.orientation, "meter": "center"}
    if pack is not None:
        for film, output in DEVELOP:
            lin = PreviewRenderer(bake_from_pack(pack, film, output, s.cct)).render(s.xyz, settings={"grain.strength": 0.0})
            lin.astype("<f4").tofile(d / f"develop_{film}_{output}.bin")
        info["develop"] = [f"{f}/{o}" for f, o in DEVELOP]
        # Development space (12 M5): preview image with at most 640 px, looks with measured or fixed light
        p = raw.develop_scene(raw.read_dng(d / "input.dng"), max_size=PROXY_SIZE)
        info["proxy"] = {"maxSize": PROXY_SIZE, "width": p.xyz.shape[1], "height": p.xyz.shape[0], "looks": []}
        for k, look in enumerate(PROXY_LOOKS):
            cct = look["cct"] or p.cct
            tables = bake_from_pack(pack, look["film"], look["output"], cct, filters=look["filters"],
                                    aging=look["aging"], cross=look["cross"])
            lin = PreviewRenderer(tables).render(p.xyz, settings={"grain.strength": 0.0})
            lin.astype("<f4").tofile(d / f"proxy_{k}.bin")
            info["proxy"]["looks"].append(dict(look, file=f"proxy_{k}.bin"))
    (d / "info.json").write_text(json.dumps(info, indent=2), encoding="utf-8")
    print(f"{name}: {info['width']}×{info['height']}, {s.cct:.0f} K, Skala {s.meter_scale:.4f}, "
          f"{100 * s.clipped_share:.2f} % blown out")


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("-o", default="out/raw_ref")
    ap.add_argument("--pack", default=None, help="preset pack for development references (e.g. out/packs)")
    ap.add_argument("--large", action="store_true",
                    help="only the large captures (12 MP, 50 MP) for memory measurement and benchmarks")
    args = ap.parse_args()
    out = Path(args.o)
    if args.large:
        make_large_case(out, "large_12mp", 4000, 3000)
        make_large_case(out, "large_50mp", 8160, 6144)  # bench_develop_50mp
        return
    pack = Pack(Path(args.pack)) if args.pack else None
    make_case(out, "rggb_d65", 6504.0, (0, 1, 1, 2), False, 0.6, False, "center", pack)
    make_case(out, "bggr_tungsten_crop", 3200.0, (2, 1, 1, 0), True, 1.3, True, "center", pack)
    make_case(out, "grbg_daylight_spot", 5503.0, (1, 0, 2, 1), True, 0.8, False, "spot")
    make_opcode_case(out, "opcodes_d65")
    make_noise_case(out, "noisy_iso3200")
    make_noise_case(out, "night_dark", peak=0.004, s=3e-4, o=2e-7, white=16383)
    make_noise_case(out, "noisy_large", scale=3)  # 1362×918, medians on the sample with q = 2
    make_noise_case(out, "night_dusk", peak=0.04, s=3e-4, o=2e-7, white=16383)  # night weight ≈ 0.55
    make_noise_case(out, "night_hot", peak=0.004, s=3e-4, o=2e-7, white=16383, hot=40)  # night capture with 40 hot single pixels (rule 2a)
    make_compressed_case(out, "ljpeg_tiles", (128, 96), 2, 1)
    make_compressed_case(out, "ljpeg_strip", None, 1, 6, restart_rows=16)
    make_burst_case(out, "burst_5")
    make_burst_case(out, "burst_edge", ((0, 0), (8, -8), (-8, 8), (8, 6), (-6, -8)))
    make_bracket_case(out, "bracket_3")
    make_bracket_case(out, "bracket_short", short_series=True)
    make_lossy_case(out, "lossy_420", (128, 128), 2)
    make_lossy_case(out, "lossy_444_crop", (160, 96), 0, crop=(6, 4, 440, 290))
    real = Path(__file__).resolve().parents[1] / "data" / "test" / "emulator_raw.dng"
    if real.exists():  # recorded with the app in the emulator (CaptureEndToEndTest)
        make_real_case(out, "emulator", real, pack)


if __name__ == "__main__":
    main()
