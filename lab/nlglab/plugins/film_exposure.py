"""nlg.op.film-exposure: scene light → exposure per emulsion layer (02, §2.1–2.2)."""

from __future__ import annotations

import numpy as np

from ..context import K_METER, Q_LENS, FilmInfo
from ..spectral import cmfs, illuminant_from_cct, load_spectrum, white_xyz, colour
from ..upsampling import SHAPE_S, get_table, model_setup, reflectance
from .base import CHUNK, Param, Plugin

LAYERS = ("red", "green", "blue")


def light_correction(ill: np.ndarray, layer_response: np.ndarray, amount: float) -> np.ndarray:
    """Factor per layer for the lab compensation of warm light casts (as in engine/src/film/pack.cpp).

    White under the scene light exposes the layers in the ratio r = H/H_green (all 1 under the film balance).
    If the light is warmer (blue weaker than red), r^−amount is applied; otherwise everything stays as it is."""
    g = ill @ layer_response
    r = g / g[1]
    if amount <= 0.0 or r[2] >= r[0]:
        return np.ones(3)
    return r ** -amount


class FilmExposure(Plugin):
    id = "nlg.op.film-exposure"
    version = "0.1.0"
    title = "Spectral exposure"
    domain_in = "scene.linear"
    domain_out = "film.exposure"
    schema = {
        "isoSpeed": Param("number", 400.0, unit="ISO", range=(1.0, 12800.0), level="expert", doc="Nennempfindlichkeit"),
        "logHRef": Param(
            "number", None, unit="log lx·s", range=(-5.0, 2.0), level="expert", optional=True,
            doc="Belichtung der Graukarte bei Nennempfindlichkeit laut Datenblatt; leer = aus ISO-Norm berechnet",
        ),
        "balance": Param(
            "object",
            fields={
                "type": Param("enum", "daylight", choices=("daylight", "tungsten"), doc="Lichtart, auf die der Film abgestimmt ist"),
                "cctK": Param("number", 5500.0, unit="K", range=(2500.0, 10000.0)),
            },
            doc="Farbbalance des Films",
        ),
        "lightCorrection": Param(
            "number", 0.35, unit="Anteil", range=(0.0, 1.0),
            doc="Labor-Ausgleich warmer Lichtstiche: Anteil, mit dem Licht wärmer als die Filmbalance (z. B. Glühlampe "
            "auf Tageslichtfilm) zur Balance zurückgeholt wird; kältere Lichtstiche bleiben",
        ),
        "sensitivities": Param(
            "object",
            fields={k: Param("spectrum", None, level="expert", optional=True, doc=f"log10-Empfindlichkeit Schicht {k}")
                    for k in LAYERS},
            level="expert",
        ),
        "sensitivityModel": Param(
            "enum", "spectra", choices=("spectra", "cie1931"), level="expert",
            doc="Herkunft der Schichtempfindlichkeit: eigene Spektren oder die Normspektralwerte x̄, ȳ, z̄ "
            "(Film ohne Farbsimulation, docs/45)",
        ),
    }

    def prepare(self, ctx) -> None:
        v = self.values
        if v["sensitivityModel"] == "cie1931":  # red, green, blue layers expose with x̄, ȳ, z̄
            sens = cmfs().T
        else:
            missing = [k for k in LAYERS if v["sensitivities"][k] is None]
            if missing:
                raise ValueError(f"{self.id}: sensitivity is missing for {', '.join(missing)}.")
            sens = np.stack([load_spectrum(self.asset(v["sensitivities"][k]), log=True) for k in LAYERS])  # (3, 81)
        cct = v["balance"]["cctK"]
        e_ref = illuminant_from_cct(cct)  # daylight film 5500 K → D55 spectrum, artificial light → Planck
        norm = e_ref @ sens.T  # neutral under the reference light gives H = H_photometric in all layers
        self.layer_response = sens.T / norm  # layer exposure per spectrum (light leak, 13 §5.4)
        self.xyz_white = norm  # x̄, ȳ, z̄ case: XYZ of white under the reference light; H / h_white · norm = scene XYZ
        self.weights = ctx.illuminant[:, None] * self.layer_response * light_correction(
            ctx.illuminant, self.layer_response, v["lightCorrection"])  # (81, 3)
        ctx.extras["film_sensitivity"] = self.layer_response

        # Front filter (13, §3.2): fold the transmission into the weights, filter factor as when measuring through it
        self.filter_factor = 1.0
        for mod in ctx.extras.get("spectral_mods", {}).values():
            plain = self.weights.sum(axis=0).mean()
            self.weights = self.weights * mod["t"][:, None]
            if mod["compensate"]:
                f = plain / max(self.weights.sum(axis=0).mean(), 1e-12)
                self.weights *= f
                self.filter_factor *= f
        # Graduated filter: second weight set, blended with the mask (H is linear in the spectrum)
        self.masked = [(mod["mask"], self.weights * mod["t"][:, None]) for mod in ctx.extras.get("masked_mods", {}).values()]
        ctx.extras["exposure_stage"] = [self]

        iso = v["isoSpeed"]
        ei = ctx.camera.exposure_index or iso
        h_mid_box = 10.0 ** v["logHRef"] if v["logHRef"] is not None else Q_LENS * K_METER / iso
        h_mid = h_mid_box * (iso / ei) * 2.0**ctx.camera.exposure_comp_ev
        self.h_white = h_mid / 0.18
        ctx.film = FilmInfo(
            iso=iso,
            exposure_index=ei,
            log10_h_mid_box=float(np.log10(h_mid_box)),
            log10_h_mid=float(np.log10(h_mid)),
            reference_illuminant=e_ref,
            reference_label=f"{v['balance']['type']} {cct:.0f} K",
        )

        # Scene XYZ (not adapted) → CAT16 to D65 → linear BT.2020 of the spectral model
        _a, d65_white, m_rgb2xyz = model_setup()
        cat = colour.adaptation.matrix_chromatic_adaptation_VonKries(
            white_xyz(ctx.illuminant), d65_white, transform="CAT16"
        )
        self.scene_to_rgb = np.linalg.inv(m_rgb2xyz) @ cat
        self.table = get_table()

    def exposure_unit(self, rgb: np.ndarray, weight_sets: list[np.ndarray] | None = None):
        """Layer exposure for linear model RGB (≥ 0, shape (N, 3)) at h_white = 1.
        Returns the exposure (or a list per weight set) and the number of values outside the
        reflectance gamut."""
        sets = [self.weights] if weight_sets is None else weight_sets
        s = rgb.max(axis=1)
        ok = s > 1e-9
        # Spectral shape at the fixed brightness SHAPE_S, never brighter than a reflectance with these color ratios
        # can be (very saturated colors: brightest reachable reflectance). Afterwards only scaled, so the
        # exposure is linear in the light and the shape depends on the color alone.
        s_eff = np.minimum(SHAPE_S, self.table.reachable_s(rgb[ok]))
        shape_rgb = rgb[ok] * (s_eff / s[ok])[:, None]  # spectral shape at brightness s_eff
        coeffs, err = self.table.fit_rgb(shape_rgb)
        refl = reflectance(coeffs)
        outs = []
        for wts in sets:
            out = np.zeros((len(rgb), 3))
            out[ok] = (refl @ wts) * (s[ok] / s_eff)[:, None]
            outs.append(out)
        n_out = int(np.count_nonzero(err > 1.0))
        return (outs[0] if weight_sets is None else outs), n_out

    def apply(self, data: np.ndarray, ctx) -> np.ndarray:
        h, w, _ = data.shape
        flat = data.reshape(-1, 3)
        out = np.zeros_like(flat)
        masks = [fn(h, w, ctx).reshape(-1) for fn, _wts in self.masked] if self.masked else []
        sets = [self.weights] + [wts for _fn, wts in self.masked]
        outside = 0
        clipped_neg = 0
        for start in range(0, len(flat), CHUNK):
            sl = slice(start, start + CHUNK)
            rgb = flat[sl] @ self.scene_to_rgb.T
            clipped_neg += int(np.count_nonzero(rgb.min(axis=1) < -1e-4))
            exposures, n_out = self.exposure_unit(np.maximum(rgb, 0.0), sets)
            outside += n_out
            e = exposures[0]
            for m, e_f in zip(masks, exposures[1:]):
                e = e + m[sl, None] * (e_f - e)  # H = (1 − m) · H + m · H_filter, graduated filters in sequence
            out[sl] = e * self.h_white
        if clipped_neg or outside:
            share = 100.0 * (clipped_neg + outside) / len(flat)
            ctx.note(f"{share:.2f} % of the pixels are outside the reflectance gamut (best possible approximation).")
        return out.reshape(h, w, 3)
