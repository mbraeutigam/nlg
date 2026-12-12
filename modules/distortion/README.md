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

## Kinds 1 to 3: fisheye and swing-lens panorama (docs/50 §11 #5, #6)

`kind` (0 … 3, rounded) selects the projection. Kind 0 is the radial lens above, unchanged. Kinds 1 to 3 treat the scene
as what it is, a rectilinear (gnomonic) image, and reproject it. The scene does not record its focal length, so the
magnitude of `amount` sets the half-diagonal field angle th that the scene is taken to cover: th = |amount| · 80°
(the sign does not count). A phone main camera covers about 84° diagonally, i.e. |amount| ≈ 0.5; larger values pretend a
wider scene and bend more. The scene focal length is fs = R / tan th, R the half diagonal (axes of `lens_aspect()`).

- **1 fisheye, full frame.** Equisolid projection, the usual fisheye mapping: an object at the angle θ from the axis lies
  at ρ = 2 f_e · sin(θ / 2). f_e is chosen so that the output corner holds the scene corner (θ = th); every output point
  then samples inside the scene and the frame stays filled. Output radius ρ → x = sin(θ / 2) = ρ / R · sin(th / 2) →
  scene radius fs · tan θ, same direction. The shader writes tan θ = 2x √(1 − x²) / (1 − 2x²) and divides by ρ
  analytically: no asin and no special case at the centre. (A first version with asin and tan differed from the lab by
  up to ΔE 7 in single pixels on the emulator GPU.)
- **2 fisheye, circular.** The same projection with an image circle inscribed in the short side. The circle edge holds
  the scene angle at the middle of the long edges, θ_e = atan(e · tan th), e = short half side / R, so the circle samples
  inside the scene. Outside the circle the light is 0 (field stop of the lens): the film stays unexposed there. The edge
  is a ramp one scene pixel wide, so that GPU and lab do not round single edge pixels to different sides. A real
  circular fisheye covers 180° in its circle; here it shows the scene's own field, which is smaller.
- **3 swing-lens panorama (cylinder).** The lens turns about a vertical axis and exposes a curved film. The swing runs
  along the long side of the image (cameras of this type swing along the long side of the film), so the result does not
  depend on how the phone is held. On the cylinder of radius f_c, x = f_c · φ (azimuth) and y = f_c · Y / √(X² + Z²).
  Back into the rectilinear scene: x_s = fs · tan φ, y_s = fs · (y / f_c) / cos φ. Straight lines across the swing stay
  straight; lines along it that lie off the centre bend towards the centre line at the ends. The output corner samples
  the scene edge (top or bottom) when Φ / cos Φ = L / fs, with Φ the half swing angle and L the long half side; the
  shader solves this with 6 Newton steps from Φ = atan(L / fs) (convex, so the steps fall monotonically onto the root).
  The middle of the short edges then samples slightly inside the scene.
- Earlier changes of the light are kept with `keep_light` as for kind 0.
- The uniforms of kind 0 stay as before ([0].z and [0].w are 0), so the existing outputs are bit-identical (lab output
  digest unchanged).
- No permanent parity case: the frozen list of parity cases (`lab/tests/test_module_parity.py`) does not accept new
  cases of existing modules. A temporary case per new kind (`distortion.amount` 0.6, kinds 1, 2, 3) matched on the
  emulator and was removed again.

| Control | Default | Meaning |
|---|---|---|
| `distortion.amount` | 0 | −1 … 1: negative barrel, positive pincushion, 0 = off; k = 0.25 · amount (about 25 % of the corner radius at ±1). For kind 1 to 3: field angle th = abs(amount) · 80° |
| `distortion.kind` | 0 | 0 lens, 1 fisheye (full frame), 2 circular fisheye, 3 swing-lens panorama (cylinder) |

- Tests: `test_distortion.py` (off = identity, inverse solves the model, line through the center stays straight, line
  near the edge bends outwards/inwards with the sign, no sample outside the frame for several aspect ratios, barrel
  magnifies the center and keeps the corner, earlier changes kept, no blur; kind 0 equals the default, kinds 1 and 3
  fill the frame for several aspect ratios and field angles, the fisheye is equisolid and keeps the corner, the circular
  fisheye is black outside the circle, the cylinder keeps lines across the swing straight, bends lines along it and its
  corner samples the scene edge). Parity cases `distortion_barrel` and `distortion_pincushion` (color chart).

## Source and License

Radial lens distortion as a polynomial in the image height: D. C. Brown, "Decentering Distortion of Lenses",
Photogrammetric Engineering 32 (1966), and "Close-Range Camera Calibration", Photogrammetric Engineering 37 (1971),
after A. E. Conrady (1919); textbook optics (Seidel distortion, third order). Only the formula of the radial term is
used; the inversion, the fill scale and the code are own work. Fisheye and cylinder: the equisolid mapping
r = 2 f sin(θ / 2) (K. Miyamoto, "Fish Eye Lens", J. Opt. Soc. Am. 54, 1964) and the cylindrical projection are
textbook geometry; the fill conditions and the code are own work. Method implemented independently, no code or text taken
over. The code of the module is the project's own code and is under the repository's license.
