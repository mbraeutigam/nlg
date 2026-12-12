# Module "anthotype": Anthotype (Anthotypie)

A print made with the juice of a plant. Paper is coated with the pressed juice of petals, leaves, roots or berries
and dried. A positive transparency is laid on it, and the sandwich lies in the sun for days or weeks. Light bleaches
the plant dye: under the clear parts of the positive the dye fades away, under the dark parts it stays. The result is a
positive print without any development or fixing: pastel colours, low contrast, in the colour of the plant. Hook
`print.color`, order 445 (after `alt_print` 440, before `cyanotype` 450), on the output (linear sRGB), so the image
becomes a monochrome print of the developed scene.

- Y = luminance of the output = transmission of the positive transparency (the output stands for the positive).
- The light destroys the dye by photolysis, a reaction of first order: the dose that reaches the paper is proportional to
  the transmission, and the surviving fraction of the dye is s = exp(−sun · Y). `sun` is the exposure as a multiple of
  the dose that bleaches the dye under clear film (Y = 1) to 1/e.
- Color by Beer-Lambert per channel: print = paper · (dye / paper)^s, with dye = reflectance of the full dye layer on
  the paper. Black (Y = 0) keeps the full dye layer, white fades nearly to the paper. Since s falls exponentially with
  Y and the dye layers are thin (luminance Dmax 0.3 to 0.8), the tonal scale is short and soft.
- `kind` 0 … 3 selects the plant juice, `kind` 4 is the diazo copy (below). A fractional value mixes paper and
  log2(dye / paper) of the two neighbouring dyes linearly (integer values are the pure dyes).
- The result is mixed with `amount`. Only the luminance of the input counts. Deterministic, exact parity.

## Juices and constants

Colors in linear sRGB, own choices from the absorption bands of the plant pigments (textbook knowledge, no measured
data). Paper: watercolour paper without optical brightener, 0.88, 0.86, 0.80 (diazo: coated copy paper, 0.87, 0.87,
0.85).

| kind | Juice | Dye layer (full) | Dmax (luminance) | Why this color |
|---|---|---|---|---|
| 0 | beetroot | 0.40, 0.10, 0.20 | 0.70 | Betanin absorbs green (maximum near 535 nm): magenta-red |
| 1 | turmeric | 0.62, 0.42, 0.04 | 0.30 | Curcumin absorbs blue (maximum near 425 nm): yellow, the lightest of the dyes |
| 2 | spinach | 0.12, 0.22, 0.05 | 0.66 | Chlorophyll absorbs blue and red (maxima near 430 and 660 nm): olive green |
| 3 | blueberry | 0.20, 0.09, 0.32 | 0.82 | Anthocyanins absorb green-yellow (maximum near 530 to 560 nm): violet |
| 4 | diazo (diazo copy, Lichtpause) | 0.07, 0.045, 0.22 | 1.14 | Azo dye of the common blue line copy: absorbs yellow to red (near 580 to 620 nm) and less in the blue: blue-violet, denser than the plant dyes |

**Diazo copy (docs/50 §11 #27).** Paper coated with a diazonium salt and a coupler is exposed under a translucent
original to ultraviolet light. The light decomposes the diazonium salt, again by first-order photolysis: the surviving
fraction is exp(−dose · transmission), exactly the law of the anthotype. Ammonia vapour then makes the coupling
reaction alkaline, and the surviving salt couples to an azo dye. So the copy is a positive of the original: dark lines
on a light ground, with a faint tint where the exposure did not destroy all of the salt. The diazo copy is a kind of
this module and not a module of its own because the image forms by the same bleach-out law; only the dye forms
afterwards, and it is denser and more permanent than a plant dye. The output of the film stands for the translucent
original; `sun` is the exposure under the lamp.

| Control | Default | Meaning |
|---|---|---|
| `anthotype.amount` | 0 | Share of the anthotype (0 = off) |
| `anthotype.kind` | 0 | Dye: 0 beetroot, 1 turmeric, 2 spinach, 3 blueberry, 4 diazo copy |
| `anthotype.sun` | 4 | Exposure in the sun (diazo: under the UV lamp), 1 … 12 times the bleaching dose (longer gives lighter midtones) |

- Viewfinder: same computation (`viewfinder: same`).
- Tests: `test_anthotype.py`, parity cases `anthotype` (beetroot), `anthotype_spinach` and `anthotype_diazo`.
- Limits: the dye bleaches with the same speed in all channels (a real dye can shift its hue while it fades); no
  brush marks of the coating, no uneven juice, no paper texture. The colors are an own analytic model; real juices vary
  with the plant, the season, the pH and the paper.

## Source and License

Anthotype: Sir John Herschel, "On the action of the rays of the solar spectrum on vegetable colours", Phil. Trans.
R. Soc. 133 (1842); diazotype (A. G. Green, C. F. Cross and E. J. Bevan, 1890; dry development with ammonia from the
1920s): public-domain history of photography and reprography. Photolysis of first order, Beer-Lambert law and the absorption
bands of betanin, curcumin, chlorophyll, the anthocyanins and azo dyes: textbook knowledge of photochemistry and plant pigments.
The colors are an own analytic model, no measured data. Own implementation based on general expertise. Method
implemented independently, no code or text taken over. The code of the module is the project's own code and is under
the repository's license.
