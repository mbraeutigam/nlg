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

| Control | Default | Meaning |
|---|---|---|
| `autochrome.amount` | 0 | Share of the Autochrome plate (0 = off) |
| `autochrome.grain_um` | 12 µm | Grain size on the film (5 … 300 µm) |

- Tests: `test_autochrome.py`, parity case `autochrome`.

## Source and License

Autochrome process of Auguste and Louis Lumière (patent 1903, long expired; product 1907): additive color screen of
dyed starch grains on a panchromatic reversal emulsion, general history of photography. The filter colors are an own
analytic approximation, no measured data. Hash finalizer after MurmurHash3 by Austin Appleby (public domain). The cell hash first mixes the inputs with the
multipliers 0x9E3779B1, 0x85EBCA77 and 0xC2B2AE3D, the 32-bit primes PRIME32_1 to PRIME32_3 of xxHash (Yann Collet,
BSD-2-Clause); only the constants are used, no code. Own
implementation based on general expertise. Method implemented independently, no code or text taken over. The code of
the module is the project's own code and is under the repository's license.
