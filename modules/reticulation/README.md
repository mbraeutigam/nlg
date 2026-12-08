# Module "reticulation": Reticulation

A temperature shock between the baths (warm developer, cold rinse) makes the swollen gelatin wrinkle. A coarse crinkle
network appears over the normal grain; the silver crowds into the ridges, so the cell borders carry extra density. Hook
`negative.density`, order 400, after the grain.

- Cellular pattern on the film in µm (`px` · µm per pixel, read name `frame.geo`): one random point per cell, F1 and F2
  are the distances to the nearest and the second nearest point. The border distance is e = (F2 − F1) / 2.
- Line: weight 1 − smoothstep(0, w, e), half width w₀ = 0.06 · cell. Below a pixel the line widens to 0.7 px and gets
  weaker by w₀ / w, so the mean density stays the same in the viewfinder and in the photo.
- Two networks: cell size and 0.43 · cell size at half weight (finer wrinkles inside the coarse cells).
- Density per layer: D · (1 + 0.5 · amount · b). The extra density follows the local density, so the network shows most
  in mid and high densities and not in clear film.
- Randomness: integer hash lowbias32 on the cell index, the same bits in the shader and in the lab. The parity is exact.

| Control | Default | Meaning |
|---|---|---|
| `reticulation.amount` | 0 | Extra density on the wrinkles (0 = off) |
| `reticulation.cell_um` | 120 µm | Mean cell size on the film (30 … 400 µm) |

- Viewfinder: same computation (`viewfinder: same`).
- Tests: `test_reticulation.py`, parity case `reticulation`.

## Source and License

Reticulation as described in general darkroom practice literature (e.g. Ansel Adams, The Negative, 1981). The cellular
pattern (distances to the nearest random points) is textbook procedural texturing (S. Worley, 1996). Own implementation
based on general expertise. Method implemented independently, no code or text taken over. The integer hash is lowbias32
by Chris Wellons (hash-prospector, https://github.com/skeeto/hash-prospector, Unlicense), the same hash as in modules/grain. The cell coordinates are combined with the primes 73856093 and 19349663 from the spatial hash of M. Teschner et al.,
"Optimized Spatial Hashing for Collision Detection of Deformable Objects" (VMV 2003); only the numbers are used. The code
of the module is the project's own code and is under the repository's license.
