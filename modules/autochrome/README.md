# Module "autochrome": Autochrome

Autochrome Lumière (1907): a random mosaic of potato-starch grains dyed orange-red, green and blue-violet (about equal
numbers, 10–15 µm) lies in front of a panchromatic black-and-white reversal emulsion; carbon black fills the gaps. Each
point of the plate shows the light of its grain, weighted by the exposure the emulsion received through that grain.
Broad, overlapping filters give the soft pastel colors. Hook `print.color`, order 500, on the output (linear sRGB).

- Filters F_k in linear sRGB: (0.85, 0.35, 0.10), (0.25, 0.75, 0.25), (0.30, 0.20, 0.85), an analytic approximation,
  not measured. Behind grain k: F_k · t_k with t_k = dot(F_k, c) / dot(F_k, 1).
- Per channel gain 1 / mean(F_k), so the mosaic average of white stays white; carbon gain 1.24 = 1 / mean grain coverage
  (0.807, measured on this mosaic). Single grains can exceed 1 in bright areas.
- Mosaic: jittered grid of cells `grain_um` in µm on the film (pixel · µm per pixel), nearest grain center among the
  3 × 3 neighbors; carbon black where the two nearest centers are almost equally far (d2 − d1 < 0.04 … 0.12 cells).
  Jitter and filter choice come from an integer hash (finalizer of MurmurHash3) evaluated in uint32 in both shader and
  lab, so the layout is the same (exact parity).
- When a grain covers less than ~2 output pixels (smoothstep 1.5 … 3 px), the result blends to the mosaic average
  Σ_k F_k F_kᵀ c / (3 · dot(F_k, 1)) with the same white gain, to avoid aliasing. The viewfinder uses only the average
  (`viewfinder: approx`, `autochrome_print_color_viewfinder`).
- `grain_um` goes up to 300 µm: real grains are 10–15 µm, but at photo resolution (e.g. 9 µm per pixel for 135 film at
  4000 px) they are below two pixels; larger values show the clumps of grains of one color seen on real plates. The
  parity chart has ~79 µm per pixel and needs 300 µm to compare the full mosaic.

## Kinds 1 and 2: regular screen plates (réseau, docs/50 §11 #32)

Besides the random grain plates there were additive screen plates and films with a regular, ruled screen of the same
three filter colours (line screens and grid screens). `kind` (0 … 2, rounded) selects the screen:

- **1 line screen:** parallel lines of width `grain_um`, red, green and blue in turn, at 45° to the image edges (so that
  they do not run along the edges). Filter index = floor((x + y) · cos 45° / w) mod 3, x and y in µm on the film.
- **2 grid screen:** rows of red lines of width w alternate with rows of green and blue squares of 2w × 2w; period 3w
  across the lines. The red line covers 1/3 of the area, each square colour 1/3 as well.
- Every filter covers a third of the area in both screens, as in the grain mosaic, so the mosaic average (white gain,
  `autochrome_average`, the viewfinder and the blend for screens below ~2 output pixels) is the same as for kind 0. A
  ruled screen has no gaps, so there is no carbon black and no carbon gain.
- The screen is a pure function of the position (no hash), the same in shader and lab (float32). The grid screen uses
  the integer row index (no division by 3) and a fixed phase of (0.371, 0.618) cells: without it, a rational image
  size put cell edges exactly on pixel centers (row 113 of the parity chart at 300 µm), where GPU and lab rounded to
  different sides.
- Kind 0 is unchanged; `[0].w` (the kind) is 0 there as before, so the existing outputs are bit-identical (lab output
  digest unchanged).
- No permanent parity case: the frozen list of parity cases (`lab/tests/test_module_parity.py`) does not accept new
  cases of existing modules. Temporary cases (`amount` 1, `grain_um` 300, kinds 1 and 2) matched on the emulator and
  were removed again.

| Control | Default | Meaning |
|---|---|---|
| `autochrome.amount` | 0 | Share of the Autochrome plate (0 = off) |
| `autochrome.grain_um` | 12 µm | Grain size on the film (5 … 300 µm); for the screens the width of one colour line |
| `autochrome.kind` | 0 | 0 starch grains, 1 line screen, 2 grid screen |

- Tests: `test_autochrome.py` (also: kind 0 equals the default, each screen colour covers a third without gaps, the line
  screen runs at 45° with the set line width, the grid screen has red lines and alternating squares, the screens change
  the image, the viewfinder stays the average), parity case `autochrome`.

## Source and License

Autochrome process of Auguste and Louis Lumière (patent 1903, long expired; product 1907): additive color screen of
dyed starch grains on a panchromatic reversal emulsion, general history of photography. The filter colors are an own
analytic approximation, no measured data. Regular line and grid screens for additive colour plates are general history
of photography (early 20th century); the geometry used here is own work. Hash finalizer after MurmurHash3 by Austin Appleby (public domain). The cell hash first mixes the inputs with the
multipliers 0x9E3779B1, 0x85EBCA77 and 0xC2B2AE3D, the 32-bit primes PRIME32_1 to PRIME32_3 of xxHash (Yann Collet,
BSD-2-Clause); only the constants are used, no code. Own
implementation based on general expertise. Method implemented independently, no code or text taken over. The code of
the module is the project's own code and is under the repository's license.
