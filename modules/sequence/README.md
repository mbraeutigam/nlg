# Module "sequence": Frame sequence (Bildfolge)

Cameras that expose one picture over a time, or several pictures one after another (docs/50 #41 to #45). One module,
because all five need the same thing: a burst of raw frames, and a rule that says which frame lights which place of the
picture.

| `kind` | Camera | Frames | Light at the place p of the picture |
|---|---|---|---|
| 0 | Slow focal-plane shutter: a slit runs over the plate | 7 | band of rows i from frame i, with the full exposure of that frame |
| 1 | Slit camera (photo finish): a fixed slit, the film runs behind it | 7 | column i from the strip in front of the slit (image center) in frame i |
| 2 | Chronophotography: many short exposures on one plate | 5 | frame 1 + Σ of the light that frames 2 … n add to it |
| 3 | Multi-lens camera: 4 lenses fire one after another | 4 | 2 × 2 small frames |
| 4 | Photo booth: strip of direct-positive paper | 4 | 4 frames along the long side of the picture |

## Path

- Capture: `interval_s` > 0 switches the shutter to a burst (`BurstPlan`, `feature/viewfinder`), as with `trichrome`. The
  frames are aligned globally to frame 1 (`align_burst_dngs`). This takes out the shake of the hand. It is one shift of the
  whole picture, so the movement of a subject in front of a still background stays.
- Fold (`prepass/`, code for callers, not a prepass of the registry): `sequence_fold.frag` adds the share of one frame to a scene
  image in XYZ. `MultiExposure::record_fold` (`modules/multi_exposure`) draws it once per frame into the target that
  otherwise holds the sum H of the multiple exposure: no new texture. `OffscreenRenderer` then binds this image as the
  scene of the film pass. So halation, bloom, grain, vignette and all other modules see the folded picture, and a lamp in a small
  frame has its halo in that small frame. Only one further frame is in memory at a time. The shader reads two scene
  images and nothing of the film (set 1 stays empty).
- The fold depends on the controls, the crop and the orientation. `OffscreenRenderer::exposures_stale` tells the darkroom
  to add the frames again after a change.
- The exposure metering can drift between the frames. The development scales each frame of a fold to the exposure (time ×
  ISO) of frame 1, otherwise the bands would show steps in brightness.

## Computation

Time t of the picture in frames: t = a · n − 0.5, a = place along the axis in the upright crop (0 … 1), n = number of frames.
Frame k weighs M_k(t) = clamp(((1 + c) / 2 − |t − k|) / c, 0, 1). ΣM_k = 1 for every c, so a still scene stays exactly as
it is (kind 0).

- **Kind 0.** Each band has the full exposure time of its own frame; nothing is shared. c = `slit` is the crossfade: a wide slit
  still lights a row while the next frame is already running. At least one pixel.
- **Kind 1.** Frame k gives the sample 0.5 + (t − k) · `slit` / n along the upright x axis, c = 1. A subject that crosses
  `slit` / n of the picture width per frame shows the same point in both frames that overlap there: it comes out whole and
  sharp, 1 / `slit` times as wide (`slit` 1: natural proportions). The interval and the slit therefore belong to the speed of
  the subject; at another speed it gets double edges. The still background repeats the strip in front of the slit: stripes.
  Time runs from left to right; movement to the left is then right way round. `reverse` is for movement to the right.
- **Kind 2.** H = B + Σ max(F_k − B, 0) · g, B = frame 1. Light on a plate only adds. A real plate also adds the background n
  times, therefore E. J. Marey used a black one; here the background counts once. The gate g = smoothstep(0.15, 0.5, log2
  (Y_k / Y_B)) is the same for all channels and keeps noise and small changes of the background out. Y is the mean of 4 × 4
  samples 2 px apart; 0.005 (5 stops below middle gray) is added to both against noise in the black. A subject darker than its background leaves no trace,
  as on a real plate.
- **Kinds 3 and 4.** Cells in the upright crop of the photo, gaps 1.2 % of the short side, unexposed (zero light, so the film
  and the paper decide how the gap looks). Each frame fills its cell, centered. 4 × 4 samples per output pixel against
  aliasing.
- **Kind 3** has a gap around every cell. The cells lie inside the normal crop, so format, zoom, border and orientation work
  as always.
- **Kind 4** puts the cells along the long side: from top to bottom in portrait, from left to right in landscape, every frame
  upright. A cell is at most 5:4, gaps only between the cells. The photo has the format of the strip, long : short =
  4 / 1.25 + 3 · 0.012 = 3.236 (`STRIP_ASPECT`), so no black area stays beside it. The app sets this format
  (`PhotoFrame.STRIP`, `core/media`) for the photo, the darkroom, the sheet and the viewfinder; the chosen aspect ratio has no
  effect meanwhile and stays in the recipe. The crop is therefore only the narrow strip: a frame takes the whole scene at
  the zoom of the crop and shows its middle 5:4 over the whole short side. In another crop the strip lies in the middle and
  the rest stays unexposed.
- **Paper of kind 4** (hooks `exposure.light` and `print.color`): direct-positive paper is orthochromatic (blue and green,
  blind to red, the weights of the wet plate) and gives a positive by reversal, without a negative. The light counts as neutral
  light of its blue and green part; the output luminance Y becomes the reflectance 0.012 + 0.858 · v / (1 + v), v = K ·
  (Y / 0.18)². K keeps 0.18. The slope there is 1.5 in the logarithm: harder than normal paper. Slightly warm base.
  The paper has one emulsion, so a lens with lateral color gives one displaced image (`plate(u)`, computed by
  `modules/lateral_ca`). Before 14.12.2026 color fringes showed below 100 % film strength.
- **Longer exposure in low light** (`auto_exposure`, kind 4 only): the paper does not see red light and its curve squares the
  rest, so a night photo would sink into black. The light of the paper is multiplied by up to 2^1.7. Measurement and formula
  are those of the wet plate (`modules/collodion/README.md`, input `dim_ev`), with the weights of the paper. All frames of a
  burst get the value of the first one.

| Control | Default | Meaning |
|---|---|---|
| `sequence.interval_s` | 0 | 0 … 3 s between the frames; 0 = off. Read by the capture; the rendering only asks whether it is above 0 |
| `sequence.kind` | 0 | camera, see above (whole steps) |
| `sequence.slit` | 0.5 | 0 … 1, kinds 0 and 1 |
| `sequence.reverse` | 0 | 0 or 1, kinds 0 and 1: from the bottom, or time from right to left |
| `sequence.auto_exposure` | 0 | Kind 4: longer exposure in low light, 0 = never, 1 = up to 1.7 EV |

- Without further frames (a photo taken without the burst, and the viewfinder): a still scene. Kinds 0 to 2 change nothing,
  kinds 3 and 4 show the one frame in all cells (hook `scene.light`, order 5, before all other modules of the hook). The
  hook moves the light after the prepasses, so halos stay at the old place; in a photo with a burst they are right.
- Fewer than 4 frames with kinds 3 and 4: the frames repeat in order.
- Off while the multiple exposure is selected. While `sequence` is on, the frames belong to it and `trichrome` has none.
- Tests: `test_sequence.py`, parity cases `sequence_*` (three further frames: the chart moved 6, 12 and 18 px to the right;
  the cases with `_single` have none).

## Limits

- 7 frames are few for kinds 0 and 1: a fast subject shows seven steps or soft double edges instead of a smooth slant.
- The slit camera in the viewfinder shows the normal picture, because stripes would make framing impossible.
- The depth map belongs to frame 1. Modules that read it (`haze`, `motion_blur`, …) use it over the folded picture.
- The simulated lens blur of the debug build works on frame 1 only.

## Source and License

Rolling slit of the focal-plane shutter (J. H. Lartigue's leaning wheel, 1912), slit cameras for races (1930s),
chronophotography (E. J. Marey, 1880s), multi-lens studio cameras (A. A. E. Disdéri, 1854) and automatic portrait booths (1920s):
public-domain history; only the physical principle is used. The numbers (gap, gate, paper curve) are our own choice from
general expertise, not measured and not from a data sheet. Own implementation, no code or text taken over. The code of
the module is the project's own code and is under the repository's license.
