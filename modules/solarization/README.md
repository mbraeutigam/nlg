# Module "solarization": Solarization

True solarization of the film: at extreme overexposure the characteristic (H&D) curve of the negative passes its
maximum density and turns over, so the density falls again with rising exposure (the "region of solarization").
Extremely bright parts of the scene (sun, lamps, strongly overexposed sky) therefore print darker again, with a smooth
transition. This is not the Sabattier effect (second exposure during development, modules `sabattier_film` and
`sabattier_paper`). Hook `exposure.logh`, order 200 (after the halation at 100), on log10 H per layer.

- Turnover t = log10(0.18 · h_white) + threshold · log10 2: the film's middle grey at EV 0 plus `threshold` stops. The
  exposure correction (`core.ev`) is not part of t, so overexposing moves more of the scene beyond the turnover.
- Per layer d = log_h − t and a smooth ramp sp(d) = 0 for d ≤ −w, (d + w)² / (4w) for |d| < w and d for d ≥ w,
  w = one stop (0.30103 in log10 H). The ramp is C1, so the fold has no kink.
- log_h' = log_h − 2 · amount · sp(d). With amount 1 the exposure above t + w is mirrored about t (t − d); with 0.5 it
  stays flat at t (plateau, "shoulder"); below 0.5 it is only compressed. Below t − w nothing changes.
- The folded exposure goes through the normal film curve of each layer (density, print, scan, slide, black-and-white
  paper). On a negative the falling density prints darker, on a slide the rising density projects darker. Each color
  layer folds on its own, so colored light can shift in color.
- The prepasses that call `chain_logh` (`adjacency_src`, `sabattier_film_src`) see the folded exposure too.
  Deterministic, exact parity.

| Control | Default | Meaning |
|---|---|---|
| `solarization.amount` | 0 | Reversal above the turnover (0 = off, 0.5 = plateau, 1 = full reversal) |
| `solarization.threshold` | 4 EV | Turnover in stops over the film's middle grey (1 … 10) |

- Viewfinder: same computation (`viewfinder: same`).
- Tests: `test_solarization.py`, parity cases `solarization` (input `bright`, Y 8 ≈ 5.5 EV over middle grey,
  threshold 4) and `solarization_lamp` (input `lamp`, Y 3000, threshold 6, amount 0.8).
- Limits: the slope of the reversal is fixed (mirror at amount 1), not measured for a film. Real solarization of modern
  films needs an overexposure of many stops; the default turnover of 4 EV is far lower so that bright lamps and the sun of a
  normal photo reach it. A scene that clips at the sensor (no HDR burst) may stay below the turnover; then lower
  `threshold` or raise the exposure correction.

## Source and License

Region of solarization of the characteristic curve: F. Hurter and V. C. Driffield, "Photo-chemical investigations and a
new method of determination of the sensitiveness of photographic plates", J. Soc. Chem. Ind. 9 (1890); C. E. K. Mees,
*The Theory of the Photographic Process* (1942). Public-domain textbook knowledge of sensitometry. The smooth fold and
its constants are an own analytic model, no measured data. Own implementation based on general expertise. Method
implemented independently, no code or text taken over. The code of the module is the project's own code and is under
the repository's license.
