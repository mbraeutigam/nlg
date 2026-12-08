# Module "uneven_dev": Uneven development

Two faults of the development, as a factor k on the density per layer (more development acts on the developed
density). Hook `negative.density`, order 500.

- **Mottle:** with too little agitation the developer exhausts unevenly; low-frequency density blotches of a few mm
  appear. Value noise on a grid of the mottle size plus an octave at 1/2.3 of it, turned by 37° against the
  grid, at half weight:
  k += 0.15 · mottle · (2n − 1), n = 0 … 1.
- **Surge marks:** with too strong agitation the developer surges through the perforations and develops the image next
  to the two long film edges more. k += 0.25 · surge · exp(−e / L), e = distance from the nearer long edge of the frame
  (µm). Tongues opposite the perforations (pitch 4.75 mm of 135 film): L = 600 + 1400 · c² µm with
  c = ½ + ½ · cos(2π · s / 4.75 mm), s along the edge.
- **Position in the frame:** `px` is the pixel center in the whole output image, `f.geo` holds its size in pixels (xy)
  and the µm per pixel (z). q = (px − size / 2) · µm per pixel is the location in µm from the center. The frame is the
  centered crop `frame_w` × `frame_h` of the output image (the photo renders the whole scene and crops afterwards). The
  viewfinder shows the camera image rotated on a portrait surface; when the orientation of the scene texture
  (`lens_aspect()`) differs from that of the output, the crop fractions swap axes. The long edges follow from the half
  extents of the frame.
- Randomness: integer hash lowbias32 on the grid points, the same bits in the shader and in the lab. The parity is exact.

| Control | Default | Meaning |
|---|---|---|
| `uneven_dev.mottle` | 0 | Density blotches (0 = off) |
| `uneven_dev.surge` | 0 | Surge marks at the long edges (0 = off) |
| `uneven_dev.scale_mm` | 4 mm | Size of the blotches on the film (0.5 … 20 mm) |

- Viewfinder: same computation (`viewfinder: same`).
- Tests: `test_uneven_dev.py`, parity case `uneven_dev`.

## Source and License

Mottle and surge marks as described in general darkroom practice literature (e.g. Ansel Adams, The Negative, 1981, on
agitation). Value noise is textbook procedural texturing. Own implementation based on general expertise. Method
implemented independently, no code or text taken over. The integer hash is lowbias32 by Chris Wellons (hash-prospector,
https://github.com/skeeto/hash-prospector, Unlicense), the same hash as in modules/grain. The cell coordinates are combined with the primes 73856093 and 19349663 from the spatial hash of M. Teschner et al.,
"Optimized Spatial Hashing for Collision Detection of Deformable Objects" (VMV 2003); only the numbers are used. The code of the module is the project's own code and is under
the repository's license.
