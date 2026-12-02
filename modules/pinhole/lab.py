"""Pinhole camera and zone plate instead of a lens (13, §3.8): lab plugin nlg.op.pinhole (module pinhole, lab only;
schema from module.yaml).

Pinhole camera: PSF = disk(D) ⊛ Airy(1.22·λ·f/D), optimum D ≈ 1.9·√(f·λ) (Rayleigh). Infinite depth of field.
Vignetting natural (cos⁴θ) and due to the thickness of the foil. The exposure time becomes long (aperture f/150 and
more), the reciprocity acts via the capture time.

Zone plate: focal length f = r₁²/λ, strongly chromatic. About 10 % of the light goes into the first-order focus, about
25 % remains as undiffracted zeroth order, which falls onto the film as a large halo (disk with the diameter of the
plate); the rest is absorbed or scattered widely. Normalized: focus : halo = 10 : 25.

Computed per RGB primary with one effective wavelength (R 610 nm, G 550 nm, B 465 nm). The kernels and the
vignetting (pinhole_kernels, pinhole_vignetting) have lived here since Plan 5b, task 5 (formerly nlglab.modkit).
scene_optics computes the pinhole camera of the preview (entry pinhole in sceneOptics from bake_exact) via scene_op,
which it fetches from the registry (nlglab.gen.modules.SCENE_OPS) without importing this module. Until Plan 5a, task 7
the code lived in nlglab/plugins/optics_special.py; moved unchanged.
"""

from __future__ import annotations

import numpy as np
from scipy import signal

from nlglab import masks
from nlglab.modkit import DIFFRACTION_LAMBDA_UM, convolve_primaries, disk_kernel, downsample, gauss_kernel, upsample
from nlglab.module_bake import scene_ops
from nlglab.modules_schema import plugin_schema
from nlglab.plugin_base import Plugin

__all__ = ["PLUGIN", "Pinhole", "bake_exact", "pinhole_kernels", "pinhole_vignetting", "SCENE_OP", "scene_op"]


# --- Kernels and vignetting (until Plan 5b, task 5 in nlglab.modkit; bodies verbatim) ---------------------------------

def pinhole_kernels(v: dict, um_per_px: float) -> list[np.ndarray]:
    """Kernels per channel of the pinhole camera (disk ⊛ Airy) or of the zone plate (first-order focus and halo), sum 1."""
    # formerly nlglab.plugins.optics_special.Pinhole.kernels (ctx.um_per_px)
    f_um, d_um = v["focalLengthMm"] * 1000.0, v["diameterMm"] * 1000.0
    out = []
    for lam in DIFFRACTION_LAMBDA_UM:
        airy_sigma = 0.42 * lam * f_um / d_um / um_per_px  # Airy disk approximated as a Gaussian
        if v["kind"] == "loch":
            k = signal.fftconvolve(disk_kernel(0.5 * d_um / um_per_px), gauss_kernel(airy_sigma), mode="full")
        else:
            # first-order focus for 555 nm; other wavelengths defocused: blur D·|λ0/λ − 1|
            c = d_um * abs(0.555 / lam - 1.0)
            focus = signal.fftconvolve(disk_kernel(0.5 * c / um_per_px), gauss_kernel(airy_sigma), mode="full")
            halo = disk_kernel(0.5 * d_um / um_per_px)
            focus, halo = _same_size(focus, halo)
            k = v["focusShare"] * focus + v["haloShare"] * halo
        out.append(k / k.sum())
    return out


def pinhole_vignetting(v: dict, h: int, w: int, um_per_px: float) -> np.ndarray:
    """Vignetting of the pinhole camera (h, w): cos⁴θ times shading by the thickness of the foil."""
    # formerly nlglab.plugins.optics_special.Pinhole.vignetting (ctx.um_per_px)
    x, y = masks.grid_mm(h, w, um_per_px)
    r = np.hypot(x, y)
    cos_t = v["focalLengthMm"] / np.hypot(v["focalLengthMm"], r)
    tan_t = r / v["focalLengthMm"]
    mech = np.clip(1.0 - (v["foilUm"] / 1000.0) * tan_t / v["diameterMm"], 0.0, 1.0)  # the foil shades obliquely
    return cos_t**4 * mech


def _same_size(a: np.ndarray, b: np.ndarray) -> tuple[np.ndarray, np.ndarray]:
    n = max(a.shape[0], b.shape[0])
    pad = lambda k: np.pad(k, ((n - k.shape[0]) // 2,) * 2)  # noqa: E731
    return pad(a), pad(b)


def scene_op(xyz: np.ndarray, values: dict, um: float, f_number: float | None) -> np.ndarray:
    """Pinhole camera on the scene light xyz (h, w, 3) for scene_optics (entry pinhole in sceneOptics, via SCENE_OPS):
    same kernels as the plugin, large kernels at reduced resolution, plus the vignetting.

    values: values of the plugin; um: µm per pixel; f_number: aperture of the camera (unused here, signature as for all
    entries of SCENE_OPS).
    """
    # formerly modules/scene_optics/lab.py diffraction_op (branch pinhole), body verbatim
    v = values
    h, w, _ = xyz.shape
    size = max(k.shape[0] for k in pinhole_kernels(v, um))
    f = 4 if size > 48 else (2 if size > 24 else 1)
    small = np.stack([downsample(xyz[..., i], f) for i in range(3)], axis=-1)
    blurred = convolve_primaries(small, pinhole_kernels(v, um * f))
    up = np.stack([upsample(blurred[..., i], f, h, w) for i in range(3)], axis=-1) if f > 1 else blurred
    return up * pinhole_vignetting(v, h, w, um)[..., None]


# Light-source operation for scene_optics: the generator adds the module to SCENE_OPS via this assignment (R73)
SCENE_OP = scene_op


# --- Lab plugin ------------------------------------------------------------------------------------------------------


class Pinhole(Plugin):
    """Pinhole camera or zone plate instead of a lens."""

    id = "nlg.op.pinhole"
    version = "0.1.0"
    title = "Pinhole camera"
    domain_in = "scene.linear"
    domain_out = "scene.linear"
    spatial = True
    schema = plugin_schema("pinhole")

    def prepare(self, ctx) -> None:
        ctx.camera.shutter_s = self.values["exposureTimeS"]  # long time: reciprocity takes effect
        ctx.camera.f_number = self.values["focalLengthMm"] / self.values["diameterMm"]

    def kernels(self, ctx) -> list[np.ndarray]:
        """Kernels per channel, sum 1 (scale ctx.um_per_px)."""
        return pinhole_kernels(self.values, ctx.um_per_px)

    def vignetting(self, h: int, w: int, ctx) -> np.ndarray:
        """Vignetting (h, w) at the scale ctx.um_per_px."""
        return pinhole_vignetting(self.values, h, w, ctx.um_per_px)

    def apply(self, data, ctx):
        h, w, _ = data.shape
        out = convolve_primaries(data, self.kernels(ctx))
        return out * self.vignetting(h, w, ctx)[..., None]


PLUGIN = Pinhole


def bake_exact(plugin, ctx, m: dict, out) -> None:
    """Exact path of preview.bake: entry in the light sources of the scene light (m["sceneOptics"], input of
    scene_optics) with the values of the plugin, the aperture of the camera and the full share (the pinhole camera
    replaces the lens).

    plugin: prepared plugin; ctx: module_bake.BakeContext (context: context after prepare); m: manifest; out: None
    (no bake). Formerly in preview.bake.
    """
    scene_ops(m).append({"op": plugin.short, "values": dict(plugin.values), "fNumber": ctx.context.camera.f_number,
                         "amount": 1.0})
