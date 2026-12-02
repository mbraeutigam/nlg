"""Aperture starbursts and star filters in the slot OPTIK (13, §3.4): lab plugin nlg.op.starburst (module starburst,
lab only; schema from module.yaml).

All kernels are energy-conserving and wavelength-dependent. Computation is done in linear RGB primaries with one
effective wavelength each (R 610 nm, G 550 nm, B 465 nm); this reproduces the color fringes (red ray tips) correctly
without splitting the image into spectral bands. Computed in XYZ, false magenta fringes would arise because X also has
a blue component. Sizes in µm on the film.

Aperture starbursts: Fraunhofer diffraction at the polygonal aperture. Each straight blade edge diffracts light
perpendicular to itself; the intensity falls along the ray like 1/r². N blades give N rays for an even number, 2N for
an odd number (opposite edges are then not parallel). The whole diffraction pattern scales with λ·N: when stopping
down the rays get longer, red longer than blue. Rounded blades weaken the rays.

Star filter: a grid of engraved lines. Each set of lines diffracts in orders perpendicular to the lines; the orders lie
at m·λ·f/g and smear, through the size of the light source, into a ray whose brightness decays outward (length ∝ λ).

The kernels (starburst_kernels, starburst_directions, spike_kernel) have lived here since Plan 5b, task 5 (formerly
nlglab.modkit). scene_optics computes the starbursts of the preview (entry starburst in sceneOptics from bake_exact)
via scene_op, which it fetches from the registry (nlglab.gen.modules.SCENE_OPS) without importing this module. Until
Plan 5a, task 7 the code lived in nlglab/plugins/optics_special.py; moved unchanged.
"""

from __future__ import annotations

import numpy as np

from nlglab.modkit import (DIFFRACTION_LAMBDA_UM, XYZ_TO_RGB, convolve_primaries, downsample, from_rgb, to_rgb,
                           upsample)
from nlglab.module_bake import scene_ops
from nlglab.modules_schema import plugin_schema
from nlglab.plugin_base import Plugin

__all__ = ["PLUGIN", "Starburst", "bake_exact", "SCENE_OP", "scene_op", "spike_kernel", "starburst_directions",
           "starburst_kernels"]


# --- Kernels (until Plan 5b, task 5 in nlglab.modkit; bodies verbatim) ----------------------------------------------

def _kernel_grid(half: int) -> tuple[np.ndarray, np.ndarray]:
    # Copy of nlglab.modkit._kernel_grid (private there, for disk_kernel and gauss_kernel); formerly
    # nlglab.plugins.optics_special._grid
    ax = np.arange(-half, half + 1, dtype=float)
    return np.meshgrid(ax, ax)


def spike_kernel(directions_deg: list[float], length_px: float, profile: str, half: int) -> np.ndarray:
    """Rays in the given directions, width 1 pixel, sum 1 (without the center).
    profile 'inverse-square': diffraction at an edge (1/r²); 'exp': star filter (e^(−r/L))."""
    x, y = _kernel_grid(half)
    r = np.hypot(x, y)
    k = np.zeros_like(r)
    for a in np.radians(directions_deg):
        along = x * np.cos(a) + y * np.sin(a)
        across = -x * np.sin(a) + y * np.cos(a)
        line = np.clip(1.0 - np.abs(across), 0.0, 1.0) * (along > 0)  # half-ray, 1 px wide
        if profile == "inverse-square":
            fall = 1.0 / (1.0 + (r / max(length_px, 0.5)) ** 2)
        else:
            fall = np.exp(-r / max(length_px, 0.5))
        k += line * fall
    k[half, half] = 0.0
    s = k.sum()
    return k / s if s > 0 else k


def starburst_directions(v: dict) -> list[float]:
    """Directions of the rays in degrees: star filter points, aperture one per blade (odd number: both edge normals)."""
    # formerly nlglab.plugins.optics_special.Starburst.directions
    if v["kind"] == "sternfilter":
        n = int(v["points"])
        return [v["rotationDeg"] + 360.0 * j / n for j in range(n)]
    n = int(v["blades"])
    count = n if n % 2 == 0 else 2 * n  # odd: rays of both edge normals
    return [v["rotationDeg"] + 360.0 * j / count for j in range(count)]


def starburst_kernels(v: dict, um_per_px: float, f_number: float | None) -> tuple[list[np.ndarray], np.ndarray]:
    """Ray kernels per channel and energy share per channel; f_number None = aperture fNumberRef from v."""
    # formerly nlglab.plugins.optics_special.Starburst.kernels (ctx.um_per_px, ctx.camera.f_number)
    n = f_number or v["fNumberRef"]
    kernels, shares = [], []
    for lam in DIFFRACTION_LAMBDA_UM:
        if v["kind"] == "blende":
            scale_um = 60.0 * lam * n  # length at which the ray drops to half (∝ λ·N)
            share = v["spikeShare"] * (n / 8.0) ** 2 * (1.0 - v["rounding"]) ** 2  # ∝ N², rounded edges weaker
            length = scale_um / um_per_px
            half = int(min(max(8 * length, 8), 1200))
            kernels.append(spike_kernel(starburst_directions(v), length, "inverse-square", half))
        else:
            length = v["lengthUm"] * lam / 0.555 / um_per_px
            share = 0.02
            half = int(min(max(5 * length, 8), 1200))
            kernels.append(spike_kernel(starburst_directions(v), length, "exp", half))
        shares.append(min(share * v["strength"], 0.5))
    return kernels, np.array(shares)


def scene_op(xyz: np.ndarray, values: dict, um: float, f_number: float | None) -> np.ndarray:
    """Starbursts on the scene light xyz (h, w, 3) for scene_optics (entry starburst in sceneOptics, via SCENE_OPS):
    same kernels as the plugin, large kernels at reduced resolution (at most ½, as in the app).

    values: values of the plugin; um: µm per pixel; f_number: aperture of the camera (None = fNumberRef from values).
    """
    # formerly modules/scene_optics/lab.py diffraction_op (branch starburst), body verbatim
    v = values
    h, w, _ = xyz.shape
    size = max(k.shape[0] for k in starburst_kernels(v, um, f_number)[0])
    f = 4 if size > 48 else (2 if size > 24 else 1)
    f = min(f, 2)  # rays are 1 px wide; downscaled more they become too wide (in the app: ½ resolution)
    small = np.stack([downsample(xyz[..., i], f) for i in range(3)], axis=-1)
    kernels, shares = starburst_kernels(v, um * f, f_number)
    spikes = convolve_primaries(small, kernels)
    rgb_mix = to_rgb(spikes) - to_rgb(small)  # only the ray share is scaled up
    up = np.stack([upsample(rgb_mix[..., i], f, h, w) for i in range(3)], axis=-1)
    return from_rgb(to_rgb(xyz) + up * shares)


# Light-source operation for scene_optics: the generator adds the module to SCENE_OPS via this assignment (R73)
SCENE_OP = scene_op


# --- Lab plugin ------------------------------------------------------------------------------------------------------


class Starburst(Plugin):
    """Aperture starbursts (diffraction at the bladed aperture) or star filter (line grid)."""

    id = "nlg.op.starburst"
    version = "0.1.0"
    title = "Starbursts"
    domain_in = "scene.linear"
    domain_out = "scene.linear"
    spatial = True
    schema = plugin_schema("starburst")

    def directions(self) -> list[float]:
        return starburst_directions(self.values)

    def kernels(self, ctx) -> tuple[list[np.ndarray], np.ndarray]:
        """Ray kernels per channel and energy share per channel (scale ctx.um_per_px, aperture ctx.camera.f_number)."""
        return starburst_kernels(self.values, ctx.um_per_px, ctx.camera.f_number)

    def apply(self, data, ctx):
        if self.values["strength"] <= 0:
            return data
        kernels, shares = self.kernels(ctx)
        rgb = data @ XYZ_TO_RGB.T
        spikes = convolve_primaries(data, kernels) @ XYZ_TO_RGB.T
        return (rgb * (1.0 - shares) + spikes * shares) @ np.linalg.inv(XYZ_TO_RGB).T  # shares per primary


PLUGIN = Starburst


def bake_exact(plugin, ctx, m: dict, out) -> None:
    """Exact path of preview.bake: entry in the light sources of the scene light (m["sceneOptics"], input of
    scene_optics) with the values of the plugin, the aperture of the camera and the strength as share.

    plugin: prepared plugin; ctx: module_bake.BakeContext (context: context after prepare); m: manifest; out: None
    (no bake). Formerly in preview.bake.
    """
    scene_ops(m).append({"op": plugin.short, "values": dict(plugin.values), "fNumber": ctx.context.camera.f_number,
                         "amount": plugin.values["strength"]})
