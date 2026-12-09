# Module "coma": Coma

Off-axis coma of the lens: a point of light away from the image center is imaged as a small comet whose tail points
radially outwards; the comet grows with the distance from the center, in the center it stays a point. Hook
`scene.light`, order 350, on the light after the lens. The module is a linear point spread function applied to all of
the scene light, weighted only by the light itself: bright points get visible tails, ordinary detail only a slight
one-sided softness towards the edge. It does not detect light sources and has no threshold.

- Physics (Seidel coma, third order): the ray through the pupil point (ρ, θ) of an image point at the distance d from
  the center lands at k · ρ² · ((2 + cos 2θ) · d + sin 2θ · J d) (J = rotation by 90°). Each pupil zone ρ gives a
  circle of radius kρ²|d| whose center lies 2kρ²|d| outwards; together they fill the 60° comet of length 3k|d|. The
  coma grows linearly with the image height, so a point in the center stays sharp.
- k = `amount` · `length` / 3: in the corner the comet is `amount` · `length` half diagonals long. d is measured in
  equal-length axes (`lens_aspect()`).
- Reference point: the comet is shifted by −k d so that its centroid stays at the geometric image point (the head lies
  k|d| inwards, the tip 2k|d| outwards). Otherwise the coma would act like a small magnification (distortion is its own
  module) and the whole image would darken by about 2k.
- Exact scatter as a gather: with s = ρ² (uniform over the pupil area) and φ = 2θ, each tap maps d → A d with
  A = α I + β J, α = 1 + k (s (2 + cos φ) − 1), β = k s sin φ. The map is linear, so the light at d comes from
  A⁻¹ d = (α d − β J d) / (α² + β²), weighted with the Jacobian 1 / (α² + β²). Light is conserved per tap. The
  weights do not depend on d, so the shader divides by the sum of the weights of the pixel: a uniform field and the
  image center stay exact, and the light of a point changes only by O(k²) on average.
- Taps: s stratified ((i + j₁) / n), φ = 2π · fract(i · 0.618034 + j₂); j₁, j₂ come per pixel from two integer R2
  hashes of the pixel position (bit-identical in the lab and on the GPU), so a bright point gives a continuous comet on
  average instead of n copies; the remaining dither shows as a fine noise in long tails. 32 taps in the photo, 12 in
  the viewfinder (`viewfinder: approx`, `coma_scene_light_viewfinder`).
- Earlier changes of the light (haze, motion blur, ghosts) are kept with `keep_light` (difference, never below the ratio form; `film_common.glsl`); the coma acts
  on the unchanged scene and the light sources of `scene_optics` are not spread by it.

| Control | Default | Meaning |
|---|---|---|
| `coma.amount` | 0 | Strength 0 … 1 (0 = off); scales the size of the comet |
| `coma.length` | 0.03 | Comet length in the corner at `amount` 1, in half diagonals (0.01 … 0.06, expert) |

- Limits: the photo has 32 taps, so with the longest comets on a large photo (about 150 px) the tail of a single bright
  point is grainy; film grain mostly hides it. A single bright pixel is reached by only about n (pixel, tap) pairs, so
  the light of its comet varies by about 1 / √n (±15 % in the photo, ±25 % in the viewfinder); over many comets and for
  sources larger than a pixel it averages out (lab test: total within 4 %). No color dependence (chromatic coma is not modeled), no vignetting of
  the pupil (a real lens clips the comet at full aperture).
- Tests: `test_coma.py` (off = identity, point in the center stays round, point near the edge gets a radial tail for
  four positions, the comet grows with the distance, light conserved for points and a uniform field, linear in the
  light, viewfinder with the same shape, earlier changes kept). Parity cases `coma` (color chart) and `coma_bright`
  (input `bright`: bright square, comets at its edges).

## Patent check

Own search on 9 December 2026 (web search, standard and extended mode; Google Patents pages read for the hits). This is
an own assessment of the publicly visible documents, no legal advice.

Queries:
- "patent simulate coma aberration image processing synthetic lens aberration"
- "patent "coma" aberration simulation bokeh image filter comet-shaped blur radial"
- "patent applying lens aberration effect to image position-dependent point spread function off-axis emulation"
- "patent digital filter emulate vintage lens character coma astigmatism single image smartphone"
- "patent "spatially varying" blur kernel oriented radially distance from image center increases toward edge image
  effect"
- extended: "patents adding simulated coma or off-axis lens aberrations to a single photograph as an artistic effect
  (lens emulation, vintage lens look), assignee and claims"
- extended: "patent synthetic defocus rendering "coma" aberration kernel varies with position in image field depth map
  smartphone portrait mode"

Patents seen and why none applies:
- US 6,900,841 B1 (Olympus, "Image processing system capable of applying good texture such as blur", filed 3 Jan
  2000): adds blur with selectable aberrations to an image with distance information, coma as a confusion circle whose
  center is offset with the distance from the image center. Closest to this module, but expired (Google Patents:
  "Expired - Fee Related", anticipated expiration 3 Jan 2020); its teaching is free to use.
- US 10,255,664 B2 (Sony, "Image processing device and method", priority 2014, active until about 2035): reproduces lens
  aberrations in a light-collection process on a **multi-viewpoint image**, with PSF data per viewpoint position and
  depth. This module uses a single image, no viewpoints, no PSF data and no depth.
- US 12,039,631 B2 (Sony, "… generating virtual images with an aberration table", priority 2020, active until about
  2041): an aberration table of converging ray vectors for an emulated lens (GUI with a coma coefficient), applied in a
  light-focusing process to a **multi-view image** with depth. Same distinction: no multi-view input, no ray-vector
  table.
- US 9,299,132 / US 9,576,220 / US 9,466,096 (blur kernel estimation and deblurring of spatially varying blur):
  estimation and removal of blur, not its synthesis.
- Patents on correcting aberrations in the camera (e.g. US 8,451,339 family), lens designs and optical attachments
  (e.g. US 10,401,634 / US 11,237,400 anamorphic attachment, US 4,908,639), lithography simulation (US 5,798,838,
  US 8,027,813), lens-flare rendering (EP 2702565) and portrait-mode defocus from a depth map (US 10,664,953,
  US 12,412,315): different subject (correction, hardware, flare, depth-driven defocus).
- US 8,824,821 (light-source detection, AGENTS.md): not touched, the module detects nothing and has no threshold.

Result: no active patent was found whose claims cover applying a radially oriented, distance-growing comet-shaped
point spread function to a single image. The closest teaching (Olympus) has expired. The module follows the textbook
Seidel coma directly.

## Source and License

Seidel aberrations of the third order: L. Seidel, "Zur Dioptrik. Über die Entwicklung der Glieder 3ter Ordnung …",
Astronomische Nachrichten 43 (1856); textbook treatment of coma (comet of circles, length 3 × the sagittal radius,
60° wedge): M. Born, E. Wolf, Principles of Optics, chapter on the geometrical theory of aberrations. Only the physical
model is used; the exact scatter-as-gather with the Jacobian weight, the sampling and the code are own work. Method
implemented independently, no code or text taken over. The code of the module is the project's own code and is under
the repository's license.
