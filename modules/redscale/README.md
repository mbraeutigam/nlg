# Module "redscale": Redscale

Color negative film loaded the wrong way round, so the light reaches the emulsion through the base. In normal loading
the light meets the blue-sensitive layer first, then the yellow filter layer, the green-sensitive layer, the
red-sensitive layer, and last the anti-halation layer and the base. Reversed, the order turns over: base and
anti-halation layer, red-sensitive layer, green-sensitive layer, yellow filter, blue-sensitive layer. The red layer
gets almost all the light, the green layer less, the blue layer almost nothing. After the normal development and
print, the image tips to red, orange and yellow. Hook `exposure.light`, order 150 (after the vignette 100, before
`collodion` 200 and `infrared` 300), on the light before `expose()`.

- Per-layer light: the exposure of a layer is the light that reaches it, i.e. the light times the transmission of all
  layers in front of it in the band where the layer is sensitive. The module works with three bands, linear sRGB R, G,
  B, as a proxy for the bands of the red-, green- and blue-sensitive layer (the film's own sensitivities stay in
  `expose()`). Each band b is scaled by k_b = 2^(amount · (log2 T_b + ev)). The operation is linear in the light: it
  acts the same on each layer light of the lateral chromatic aberration (`lateral_ca`, `L.layer[l]`, each exposed with
  its own call of the hook) and on the light of the neutral reference of the strength.
- T_b = transmission in front of the layer at reversed loading divided by the one at normal loading, because the film
  data (sensitometry) already contain the losses of normal loading.
- `ev` adds exposure to all bands (photographers rate the film 1 to 3 stops lower). `amount` blends in log exposure
  between normal (0) and reversed loading (1).
- Deterministic and linear, exact parity.

## Constants

Estimates of the order of magnitude from the textbook structure of a color negative film, no measured or manufacturer
data:

| Constant | Value | Reason |
|---|---|---|
| scatter of one emulsion layer | T = 0.7 (all bands) | Unexposed emulsion is turbid: the silver halide grains scatter part of the light out of the direct path |
| own blue absorption of a red- or green-sensitive layer | T = 0.3 (blue) | Every silver halide absorbs blue and is sensitive to it; sensitizing dyes only add red or green. This is why the yellow filter exists |
| yellow filter layer | D = 1.0 (blue) | Blocks most blue from the lower layers; transparent to green and red |
| base and anti-halation layer | D = 0.5 (neutral) | Absorbs the light that would come back from the back of the base (twice through it: D = 1.0) |

| Layer (band) | Normal: in front of the layer | Reversed: in front of the layer | T = reversed / normal | log2 T |
|---|---|---|---|---|
| red (R) | blue layer, green layer: 0.7 · 0.7 = 0.49 | base + anti-halation: 0.316 | 0.645 | −0.63 |
| green (G) | blue layer: 0.7 | base + anti-halation, red layer: 0.316 · 0.7 | 0.316 | −1.66 |
| blue (B) | nothing: 1 | base + anti-halation, red and green layer (0.7 · 0.3 each), yellow filter (0.1) | 0.0014 | −9.5 |

| Control | Default | Meaning |
|---|---|---|
| `redscale.amount` | 0 | Blend between normal (0, off) and reversed loading (1) |
| `redscale.ev` | 1 | Extra exposure in EV (0 … 3) |

- Viewfinder: same computation (`viewfinder: same`). With lateral CA the viewfinder exposes once and adds the layer
  ratios of the unchanged light (core approximation of `exposure_layers`); the photo is exact per layer.
- Tests: `test_redscale.py`, parity cases `redscale` (amount 1, ev 1.5) and `redscale_half` (amount 0.5, ev 0).
- Not modelled: the mirror reversal of the image (the plan's `mirror` switch, see below), the extra blue exposure of
  the red layer (no yellow filter in front of it when reversed), halation from the missing anti-halation layer behind
  the emulsion, and the spectral detail inside each band.
- Mirror reversal: not built. A mirror in the hooks `scene.light` would mirror only the scene after the light sources
  (bloom of `scene_optics`) and before the depth-dependent and remapping modules, which then act at the wrong place.
  The right place is the output orientation (mirrored EXIF orientation in the development and a mirrored viewfinder),
  which is outside the module.

## Source and License

Structure of a color negative film (layer order, yellow filter layer, anti-halation layer) and the native blue
sensitivity of silver halides: textbook knowledge of photographic chemistry (e.g. T. H. James, The Theory of the
Photographic Process, 4th ed., 1977). Redscale as a photographic technique: general knowledge. The transmissions are own
estimates of the order of magnitude, no measured data. Own implementation based on general expertise. Method
implemented independently, no code or text taken over. The code of the module is the project's own code and is under
the repository's license.
