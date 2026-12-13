# Module "metal_toning": Metal toning (Metalltonung)

Toners for a black-and-white print that go beyond selenium, sepia and iron blue (module `toning`): gold, gold over sepia,
copper and green. The silver of the print is converted into a compound (or covered with it), and this compound absorbs
differently in each color channel. Hook `print.color`, order 420: after `lith` (400) and `posterize` (410), before the
alternative prints (440 …) and `hand_color` (520).

- Silver density D = −log10 Y, Y = luminance of the output (limited to 1e-4 … 1). The share `amount` of the silver is
  converted. The compound has the density e · D per channel (Beer–Lambert), the rest stays silver:
  result = c · Y^(`amount` · (e − 1)). The paper white has no silver, so it keeps its color.
- A fractional `kind` mixes the factors e of the two neighbouring toners linearly.

| `kind` | Toner | e (r, g, b) | Compound and look |
|---|---|---|---|
| 0 | Gold | 1.234, 1.035, 0.932 | Gold on the silver grains absorbs more orange and red: blue-black |
| 1 | Gold over sepia | 0.255, 0.909, 1.401 | Silver sulfide with gold absorbs blue and green: orange-red |
| 2 | Copper | 0.502, 0.957, 1.177 | Copper ferrocyanide absorbs blue-green: red-brown, pink in the highlights, lower density |
| 3 | Green | 1.378, 1.018, 1.401 | Iron blue on sepia: one absorbs red, the other blue, so green remains |

- **Table e.** Each compound has an approximate absorption spectrum, normalized to 1 at 550 nm and multiplied by its
  covering power (gold 1.05, gold over sepia 0.9, copper 0.9, green 1.05). `test_metal_toning.py` holds the spectra and
  derives the table from them (silver density 0.75, D65, linear sRGB).

| Control | Default | Meaning |
|---|---|---|
| `metal_toning.amount` | 0 | Share of the silver that is converted (0 = off) |
| `metal_toning.kind` | 0 | 0 gold, 1 gold over sepia, 2 copper, 3 green; values in between mix |

- **Why not new toners in `toning` (docs/50 #16 to #19 planned that):** `lab/tests/data/plugin_schemas_v1.json` freezes the
  choices of the plugin `nlg.op.toning`, so that saved recipes stay valid. The way for something new is a module of its own
  (docs/46 §8). As a live module it also needs no new entry in the app pack and has a strength slider in the look card.
- The look card offers it only with a black-and-white film or black-and-white paper. On a color image the toner would tint
  the colors.
- With a toner of `toning` selected, both add up: this module takes the toned density for silver.
- Viewfinder: same computation (`viewfinder: same`).
- Tests: `test_metal_toning.py`, parity cases `metal_toning`, `metal_toning_gold_sepia`, `metal_toning_copper` and
  `metal_toning_green`.
- Limits: one factor per channel instead of a spectrum; every tone is converted evenly (no partial toning of the highlights
  only, as the bleach control of `toning` does); no blue cast of the paper from the iron blue.

## Source and License

Known chemistry of the toners (gold on silver grains, silver sulfide, copper ferrocyanide, Prussian blue) and their hues:
textbook knowledge of darkroom practice. The absorption spectra are own approximations, no measured data and no
manufacturer data. Density per channel: Beer–Lambert law. Own implementation based on general expertise. Method implemented
independently, no code or text taken over. The code of the module is the project's own code and is under the repository's
license.
