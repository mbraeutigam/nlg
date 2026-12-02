"""Long exposure by stacking (13, §4): lab plugin nlg.op.stack (exact path) and the call site scene.frames of the
preview (module stack, lab only; schema from module.yaml).

Exposure is the integral of the illuminance over time. An image sequence (raw series, video) is averaged in
`scene.linear`, H = t · Ē. Moving things blur for real; the virtual time t goes into the reciprocity. The exposure is
measured by the virtual camera as usual (virtual gray filter via aperture and time). Handheld: alignment of each
image to the first (shift via phase correlation), moving parts stay blurred.

Until Plan 5a, task 7 the plugin lived in nlglab/plugins/capture.py, the preview computation in
preview.PreviewRenderer.render and the manifest entry in preview.bake; everything moved here unchanged.
"""

from __future__ import annotations

import numpy as np
from scipy import ndimage

from nlglab.modules_schema import plugin_schema
from nlglab.plugin_base import Plugin

__all__ = ["PLUGIN", "Stack", "bake_exact", "scene_frames", "shift_to"]


def shift_to(ref: np.ndarray, img: np.ndarray) -> np.ndarray:
    """Shift of img onto ref (integer + sub-pixel via phase correlation of the brightness)."""
    a = ref.mean(axis=-1)
    b = img.mean(axis=-1)
    fa, fb = np.fft.fft2(a - a.mean()), np.fft.fft2(b - b.mean())
    cross = fa * np.conj(fb)
    corr = np.fft.ifft2(cross / np.maximum(np.abs(cross), 1e-12)).real
    dy, dx = np.unravel_index(np.argmax(corr), corr.shape)
    h, w = a.shape
    dy = dy - h if dy > h // 2 else dy
    dx = dx - w if dx > w // 2 else dx
    return np.stack([ndimage.shift(img[..., i], (dy, dx), order=1, mode="nearest") for i in range(img.shape[-1])], axis=-1)


class Stack(Plugin):
    id = "nlg.op.stack"
    version = "0.1.0"
    title = "Long exposure (stacking)"
    domain_in = "scene.linear"
    domain_out = "scene.linear"
    spatial = True
    schema = plugin_schema("stack")

    def prepare(self, ctx) -> None:
        ctx.camera.shutter_s = self.values["durationS"]  # reciprocity sees the virtual time

    def apply(self, data, ctx):
        frames = ctx.sources.get("frames", [])
        if not frames:
            raise RuntimeError(f"{self.id}: no image sequence (ctx.sources['frames']) present.")
        acc = np.asarray(data, dtype=float).copy()
        for f in frames:
            f = np.asarray(f, dtype=float)
            if f.shape != acc.shape:
                raise ValueError(f"{self.id}: all images of the sequence need the same size.")
            acc += shift_to(data, f) if self.values["handheld"] else f
        return acc / (1 + len(frames))  # mean; the virtual camera measures the exposure


PLUGIN = Stack


def bake_exact(plugin, ctx, m: dict, out) -> None:
    """Exact path of preview.bake: values for the preview into the manifest (m["stack"]: durationS, handheld). The
    viewfinder averages continuously (accumulation buffer), the time goes into the reciprocity (prepare sets the
    exposure time).

    plugin: prepared plugin; ctx: module_bake.BakeContext (unused); m: manifest; out: None (no bake).
    """
    m["stack"] = {"durationS": plugin.values["durationS"], "handheld": plugin.values["handheld"]}


def scene_frames(scene_xyz: np.ndarray, ctx: dict, u: dict) -> np.ndarray:
    """Call site scene.frames of the preview (before the exposure): mean of scene_xyz and the further images of the
    sequence ctx["frames"] (handheld: each image aligned to scene_xyz). Without m["stack"] in the manifest
    (u["manifest"]) scene_xyz is returned unchanged; with it but without further images it is a ValueError."""
    st = (u.get("manifest") or {}).get("stack")
    if st is None:
        return scene_xyz
    frames = ctx.get("frames")
    if not frames:
        raise ValueError("Long exposure: further images of the sequence are missing (frames=…).")
    acc = np.asarray(scene_xyz, dtype=float).copy()
    for fr in frames:
        acc += shift_to(scene_xyz, fr) if st["handheld"] else fr
    return acc / (1 + len(frames))
