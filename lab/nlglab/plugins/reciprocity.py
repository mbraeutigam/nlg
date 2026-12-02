"""nlg.op.reciprocity: Schwarzschild effect (reciprocity failure) per pixel and layer (02, §2.2).

Silver halide responds more weakly than H = E · t would suggest at very low and very high illuminance.
The manufacturer tables give the required correction c(t) in stops for a
correctly metered gray card at exposure time t. From this follows the failure function over the
illuminance: f(E_k) = c_k with E_k = 2^c_k · H_graycard / t_k (correction via the aperture).

Each pixel gets the failure of its own illuminance E = H / t. Dark image areas
therefore lose more than bright ones on long exposures: the contrast rises, as in practice
(manufacturers then recommend shorter development). The characteristic curves of the datasheet were measured at a
fixed sensitometer time and already contain its failure; therefore only the
difference f(H/t) − f(H/t_ref) is applied. Color filters of the table (e.g. 5M) are converted into
layer values when the data is generated.
"""

from __future__ import annotations

import numpy as np

from ..spectral import read_csv_table
from .base import Param, Plugin

LAYERS = ("red", "green", "blue")
MAX_STOPS = 8.0  # upper limit when extrapolating to very low illuminance


class Reciprocity(Plugin):
    id = "nlg.op.reciprocity"
    version = "0.1.0"
    title = "Reciprocity failure"
    domain_in = "film.exposure"
    domain_out = "film.exposure"
    schema = {
        "amount": Param("number", 1.0, unit="Faktor", range=(0.0, 2.0), doc="Stärke des Effekts (1 = laut Hersteller)"),
        "exposureTimeS": Param("number", None, unit="s", range=(1e-6, 36000.0), optional=True,
                               doc="Belichtungszeit; leer = Verschlusszeit der Aufnahme"),
        "referenceTimeS": Param("number", 0.01, unit="s", range=(1e-5, 10.0), level="expert",
                                doc="Belichtungszeit der Datenblatt-Kennlinien (Sensitometer); deren Fehler steckt schon in der Kurve"),
        "table": Param("curve", None, level="expert",
                       doc="Spalten: Belichtungszeit (s), Korrektur in Blenden für R, G, B"),
        "extrapolate": Param("bool", True, level="expert",
                             doc="über die längste Tabellenzeit hinaus mit der letzten Steigung fortsetzen"),
    }

    def prepare(self, ctx) -> None:
        t = read_csv_table(self.asset(self.values["table"]))
        if t.shape[1] != 4:
            raise ValueError(f"{self.id}: table needs 4 columns (time, R, G, B).")
        h_box = ctx.film.log10_h_mid_box if ctx.film else 0.0
        self.log_e = []  # per layer: log10 illuminance of the sample points (ascending)
        self.stops = []
        for i in range(3):
            c = t[:, 1 + i]
            log_e = h_box + c * np.log10(2.0) - np.log10(t[:, 0])
            order = np.argsort(log_e)
            if np.any(np.diff(log_e[order]) <= 0):
                raise ValueError(f"{self.id}: table yields no unambiguous failure function (layer {LAYERS[i]}).")
            self.log_e.append(log_e[order])
            self.stops.append(c[order])
        ctx.extras.setdefault("exposure_stage", []).append(self)  # for further partial exposures (13, §4.1)

    def failure(self, log_e: np.ndarray, i: int) -> np.ndarray:
        """Correction in stops for layer i at log10 illuminance log_e."""
        xs, cs = self.log_e[i], self.stops[i]
        f = np.interp(log_e, xs, cs)
        if self.values["extrapolate"] and len(xs) >= 2:
            slope = (cs[1] - cs[0]) / (xs[1] - xs[0])  # direction of low illuminance
            if slope < 0:
                low = log_e < xs[0]
                f = np.where(low, cs[0] + slope * (log_e - xs[0]), f)
        return np.clip(f, 0.0, MAX_STOPS)

    def apply(self, data: np.ndarray, ctx) -> np.ndarray:
        amount = self.values["amount"]
        if amount == 0 or (ctx is not None and ctx.extras.get("reference", False)):
            return data
        t = self.values["exposureTimeS"] or ctx.camera.shutter_s
        t_ref = self.values["referenceTimeS"]
        log_h = np.log10(np.maximum(data, 1e-12))
        out = np.empty_like(data)
        for i in range(3):
            # Only the difference to the sensitometer time: the characteristic curve already contains its failure.
            df = self.failure(log_h[..., i] - np.log10(t), i) - self.failure(log_h[..., i] - np.log10(t_ref), i)
            out[..., i] = data[..., i] * 2.0 ** (-amount * df)
        return out
