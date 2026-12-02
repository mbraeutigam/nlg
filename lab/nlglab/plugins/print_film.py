"""nlg.op.print: expose and develop a negative on print film (02, §2.7 A; Cinema Print).

Per pixel:
1. Spectral transmittance of the negative from its dye model (ctx.dyes during prepare).
2. Exposure of each print film layer: printing light × transmittance × layer sensitivity. Normalized so
   that a clear spot gets the same exposure in all layers (as in the sensitometer on which the
   characteristic curves were measured).
3. Light determination (timing): following the LAD method of the cinema labs, the gray card of the negative is printed to a
   visual neutral gray of density 1.0 under the projection light. Printer light points shift the
   result per color (1 point = 0.025 log H; more light = denser, darker print). To printerPoints
   (light determination of the user) come the lookPoints of the film (printLook in the film preset) as character.
4. Layer curves of the print film → dye amounts. After that the dye model of the print film applies
   (ctx.dyes is replaced) so that the projection views the print.
"""

from __future__ import annotations

import numpy as np
from scipy.interpolate import PchipInterpolator

from ..context import DyeModel
from ..spectral import cmfs, illuminant, load_spectrum, read_csv_table
from .base import CHUNK, Param, Plugin

LAYERS = ("red", "green", "blue")
DYES = ("cyan", "magenta", "yellow")
POINT_LOG = 0.025  # one printer light point
VIEWING = {"xenon": "6000K", "D50": "D50", "D65": "D65"}  # short-arc xenon ≈ daylight 6000 K in the visible range


class Print(Plugin):
    id = "nlg.op.print"
    version = "0.1.0"
    title = "Print on print film"
    domain_in = "film.density"
    domain_out = "film.density"
    schema = {
        "printerLight": Param("enum", "3200K", choices=("3200K", "3400K"), level="expert",
                              doc="Kopierlampe (Glühlampe; Wärmeschutzglas nicht spektral modelliert)"),
        "timing": Param("enum", "lad", choices=("lad", "fixed"),
                        doc="lad: Graukarte des Negativs wird visuelles Neutral der Dichte ladDensity; fixed: feste Lichter"),
        "ladDensity": Param("number", 1.0, unit="D", range=(0.5, 1.6), level="expert", doc="Ziel-Dichte des LAD-Felds"),
        "viewingLight": Param("enum", "xenon", choices=tuple(VIEWING), level="expert", doc="Licht für das LAD-Neutral"),
        "fixedLogH": Param("object", fields={k: Param("number", 0.0, unit="log H", range=(-3.0, 3.0), level="expert") for k in LAYERS},
                           level="expert", doc="Exposure offset per layer when timing = fixed"),
        "printerPoints": Param("object", fields={k: Param("number", 0.0, unit="Punkte", range=(-50.0, 50.0)) for k in LAYERS},
                               doc="Light determination: + more light of this color (print denser in the complementary color)"),
        "lookPoints": Param("object", fields={k: Param("number", 0.0, unit="Punkte", range=(-20.0, 20.0), level="expert")
                                              for k in LAYERS}, level="expert",
                            doc="Character of the film on the print (printLook of the film preset): points added to the "
                                "light determination, + more light of this color"),
        "sensitivities": Param("object", fields={k: Param("spectrum", None, level="expert") for k in LAYERS}, level="expert"),
        "curves": Param("object", fields={k: Param("curve", None, level="expert") for k in LAYERS}, level="expert"),
        "dyes": Param("object", fields={k: Param("spectrum", None, level="expert") for k in (*DYES, "base")}, level="expert"),
    }

    def prepare(self, ctx) -> None:
        if ctx.dyes is None or ctx.reference_probe is None or ctx.film is None:
            raise RuntimeError(f"{self.id} needs a developed negative before it.")
        v = self.values
        self.negative = ctx.dyes
        light = illuminant(v["printerLight"])
        sens = np.stack([load_spectrum(self.asset(v["sensitivities"][k]), log=True) for k in LAYERS])
        w = light[:, None] * sens.T
        self.w = w / w.sum(axis=0, keepdims=True)  # clear spot → exposure 1 in all layers
        self.curves, self.range, self.tables = [], [], []
        for k in LAYERS:
            t = read_csv_table(self.asset(v["curves"][k]))
            self.curves.append(PchipInterpolator(t[:, 0], t[:, 1], extrapolate=False))
            self.range.append((float(t[0, 0]), float(t[-1, 0])))
            self.tables.append(t)
        self.print_dyes = DyeModel(
            dyes=np.stack([load_spectrum(self.asset(v["dyes"][n])) for n in DYES]),
            base=load_spectrum(self.asset(v["dyes"]["base"]), fill=None), names=DYES)
        view = illuminant(VIEWING[v["viewingLight"]])
        self.view = view[:, None] * cmfs()
        self.view_white = np.ones(len(view)) @ self.view  # open image window
        if v["timing"] == "lad":
            gray = ctx.reference_probe(np.full((1, 3), 10.0 ** ctx.film.log10_h_mid_box))
            silver = getattr(self.negative, "silver", None)
            mode = "gray" if silver is not None and silver.compensate else True  # light determination on the negative as it is
            self.offset = self._lad_offset(self._log_exposure(gray, calibration=mode)[0], v["ladDensity"]) + self._look()
        else:
            self.offset = np.array([v["fixedLogH"][k] for k in LAYERS])
        ctx.dyes = self.print_dyes
        ctx.extras["print_fog"] = np.array([float(t[:, 1].min()) for t in self.tables])  # print: fog per layer
        ctx.extras["print_plugin"] = self
        self._gray_log_e = None
        if v["timing"] == "lad":
            self._gray_log_e = self._log_exposure(gray, calibration=mode)[0]

    def retime(self) -> None:
        """Redo the light determination, e.g. when the print retains silver (13, §5.1): gray card back to LAD."""
        if self._gray_log_e is not None:
            self.offset = self._lad_offset(self._gray_log_e, self.values["ladDensity"]) + self._look()

    def _look(self) -> np.ndarray:
        """Printer light points of the film character (lookPoints) as log-H offset per layer, unit like POINT_LOG."""
        return np.array([self.values["lookPoints"][k] for k in LAYERS]) * POINT_LOG

    def _log_exposure(self, neg_amounts: np.ndarray, calibration: bool = False) -> np.ndarray:
        e = self.negative.transmittance(neg_amounts, calibration) @ self.w
        return np.log10(np.maximum(e, 1e-12))

    def _develop(self, log_e: np.ndarray) -> np.ndarray:
        out = np.empty_like(log_e)
        for i, curve in enumerate(self.curves):
            lo, hi = self.range[i]
            out[..., i] = curve(np.clip(log_e[..., i], lo, hi))
        return out

    def _lad_offset(self, log_e_gray: np.ndarray, density: float) -> np.ndarray:
        """Offset per layer so that the gray card appears as a visual neutral of density `density`."""
        target = self.view_white * 10.0 ** -density

        def resid(off):
            amounts = self._develop((log_e_gray + off)[None, :])
            xyz = self.print_dyes.transmittance(amounts) @ self.view
            return np.log10(np.maximum(xyz[0], 1e-12) / target)

        # Starting value in the steep part of the curves: every dye amount ≈ target density (a neutral consists of similar amounts)
        start = np.array([np.interp(density, self.tables[i][:, 1], self.tables[i][:, 0]) for i in range(3)])
        off = start - log_e_gray
        for _ in range(60):
            r = resid(off)
            if np.abs(r).max() < 1e-6:
                break
            jac = np.empty((3, 3))
            for j in range(3):
                step = np.zeros(3)
                step[j] = 1e-4
                jac[:, j] = (resid(off + step) - resid(off - step)) / 2e-4
            off = off - np.clip(np.linalg.solve(jac, r), -0.5, 0.5)
        if np.abs(resid(off)).max() > 1e-3:
            raise ValueError(f"{self.id}: LAD light determination does not converge (remainder {resid(off)}).")
        return off

    def apply(self, data: np.ndarray, ctx) -> np.ndarray:
        shape = data.shape
        flat = data.reshape(-1, 3)
        pts = np.array([self.values["printerPoints"][k] for k in LAYERS]) * POINT_LOG
        out = np.empty_like(flat)
        # only for the image itself, not for probes and tables (their shape is not the image size)
        is_image = ctx is not None and tuple(shape[:2]) == tuple(ctx.extras.get("image_shape", ()))
        dodge = ctx.extras.get("print_ev") if is_image else None
        ev = dodge.ev_map(shape[0], shape[1], ctx).reshape(-1, 1) * np.log10(2.0) if dodge is not None else None
        for start in range(0, len(flat), CHUNK):
            log_e = self._log_exposure(flat[start : start + CHUNK]) + self.offset + pts
            if ev is not None:
                log_e = log_e + ev[start : start + CHUNK]
            out[start : start + CHUNK] = self._develop(log_e)
        return out.reshape(shape)


class PaperColor(Print):
    """nlg.op.paper-color: enlarge a negative onto color paper (color print process), then view it as a print in reflected light.

    Like the cinema print: layer sensitivities, characteristic curves (status A, reflected light) and dyes from the
    datasheet. The light determination puts the gray card of the negative on a visual neutral under D50; the target
    is the reflectance of the gray card itself (18 % → 0.74 D, estimate, not a datasheet value). After that comes
    nlg.op.reflection (paper white, surface, viewing light).
    """

    id = "nlg.op.paper-color"
    version = "0.1.0"
    title = "Color print"
    domain_out = "print.density"
    schema = {**Print.schema,
              "ladDensity": Param("number", 0.74, unit="D", range=(0.4, 1.2), level="expert",
                                  doc="Ziel-Dichte der Graukarte im Abzug (0,74 = 18 % Remission)"),
              "viewingLight": Param("enum", "D50", choices=tuple(VIEWING), level="expert",
                                    doc="Licht für das Neutral der Lichtbestimmung (Abzug: D50)")}
