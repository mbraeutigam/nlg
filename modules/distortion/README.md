# Module "distortion": Distortion

Radial distortion of the lens: straight lines that do not pass through the image center are imaged curved. Barrel
distortion (negative values) bulges them outwards, pincushion distortion (positive values) bends them towards the
center. Hook `scene.light`, order 450, on the light after the lens. Purely geometric: the module remaps the scene and
blurs nothing.

- Model (Brown–Conrady, one radial coefficient): a scene point at the radius r is imaged at r_d = r · (1 + k · r²),
  k = 0.25 · `amount`. r is measured from the center of the scene image in equal-length axes (`lens_aspect()`), in
  units of the half diagonal of the scene image (corner = 1), like the lateral chromatic aberration.
- The shader computes, per output point, the scene point that the lens images there: it inverts the cubic with four
  Newton steps on u = r / r_d (start u = 1 − k r_d²). For |k| ≤ 0.25 the cubic is monotonic up to the corner
  (1 + 3k r² ≥ 0.25) and the residual stays below 1e-9.
- Fill scale m (output radius ρ lies at r_d = m · ρ in the distorted image), derived so that the frame stays filled and
  no sample falls outside the scene image:
  - barrel (k < 0): the distorted image of the scene border is tightest in the corner, r_d = 1 + k. m = 1 + k, so the
    output corner samples exactly the scene corner. The center is magnified by 1 / (1 + k) (at most 1.33).
  - pincushion (k > 0): along the direction θ the scene border at radius e(θ) is imaged at e · (1 + k e²); the frame
    border at m · e fits inside if m ≤ 1 + k e². The smallest e is the middle of the long edges, e = short half side /
    half diagonal, so m = 1 + k · e². The corners then sample slightly inside the scene.
  - The image crop (`frame_w`, `frame_h`) lies inside the scene image, so it stays filled as well. The distortion
    belongs to the lens, so its center is the center of the scene image and its unit the scene half diagonal.
- Earlier changes of the light: kept with `keep_light(xyz, scene_xyz(q), scene_xyz(p))` (difference, never below the ratio
  form; `film_common.glsl`), like the other modules in `scene.light`.
  This is the only choice the hook allows: a hook can sample only the unchanged scene, not the light after earlier
  modules. For a pure remap it is exact as long as the earlier change Δ = xyz − scene_xyz(p) is smooth (haze, the
  overall level, soft glows): Δ(p) ≈ Δ(q). For sharp earlier changes (motion blur, prism image, light sources and
  bloom of `scene_optics` in `scene.source`) and for the later lateral chromatic aberration (`scene.layers`, which also
  samples the undistorted scene), Δ stays at the undistorted place while the scene moves; with strong distortion this
  shows as a faint copy of sharp edges at their undistorted place. The clean fix is a core change (a coordinate hook
  before `scene.source`, so that all scene modules see the distorted position); it is outside this module. The order
  450 (after all other `scene.light` modules) changes nothing about this; it only keeps the remap last in the chain.
- Cost: two scene samples and a few ALU operations per pixel, the same in the viewfinder (`viewfinder: same`).

| Control | Default | Meaning |
|---|---|---|
| `distortion.amount` | 0 | −1 … 1: negative barrel, positive pincushion, 0 = off; k = 0.25 · amount (about 25 % of the corner radius at ±1) |

- Tests: `test_distortion.py` (off = identity, inverse solves the model, line through the center stays straight, line
  near the edge bends outwards/inwards with the sign, no sample outside the frame for several aspect ratios, barrel
  magnifies the center and keeps the corner, earlier changes kept, no blur). Parity cases `distortion_barrel` and
  `distortion_pincushion` (color chart).

## Source and License

Radial lens distortion as a polynomial in the image height: D. C. Brown, "Decentering Distortion of Lenses",
Photogrammetric Engineering 32 (1966), and "Close-Range Camera Calibration", Photogrammetric Engineering 37 (1971),
after A. E. Conrady (1919); textbook optics (Seidel distortion, third order). Only the formula of the radial term is
used; the inversion, the fill scale and the code are own work. Method implemented independently, no code or text taken
over. The code of the module is the project's own code and is under the repository's license.
