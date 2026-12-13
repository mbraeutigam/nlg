# 50 – Effects Wave 3 (Plan)

State of 11.12.2026. Plan only, nothing is built yet. The user approved wave 3a (§3) and asked for 50 further effects (§11, wave 3b).

**Basis:**
- docs/46: modules (structure, hooks, generator, texture limit §8, depth `scene.depth` §5.3).
- docs/47, docs/48: effect waves 1 and 2, look card section "Spezialeffekte".
- docs/33: list of block ideas; docs/13: creative blocks.
- docs/39: patent review; docs/12 §6: parity engine ↔ lab.
- AGENTS.md: licenses, removed features with open patent situation.

**Next step after this wave:** separation of film presets and effects (own document, docs/51). §8 notes what this wave already prepares for it.

## 1. Selection rules

An effect is in this plan only if all of these hold:

1. **Real analog cause.** A process, a material or an optical effect that photographers used or met. The module simulates the cause, not a filter that only looks similar.
2. **Useful as a look.** The result is an image that someone wants to keep. No artefacts that only disturb. Counter-example: the Newton rings (`newton`, docs/47), removed on 9.12.2026 because the coloured circles were not liked.
3. **Free.** Own implementation from physics or textbook knowledge. No third-party code or data, no brand names in labels or texts, no open patent (docs/39). Effects with a possible patent risk are in §5 and are not built before a check.
4. **Fits the module system.** A module in `modules/<id>/` with `module.yaml`, `lab.py`, `engine.cpp`, `stage.glsl`, tests and exact parity, like waves 1 and 2. No new texture (the budget is 19 of 19, docs/46 §8), unless §6 says otherwise.
5. **Off by default.** All controls default to "off". A film looks as before until the effect is switched on.

## 2. Already present (no new work)

The user asked for some effects that the app already has:

| Wish | Where it is | Note |
|---|---|---|
| Long exposure | Capture mode "Lang" (docs/25), module `stack` in the lab | Mean of up to 240 raw frames in Bayer space, "Weich" and "Lichtspuren". Runs on the Pixel since 7.11.2026. It is a capture mode, not part of a look. §8 notes that the separation can change this. |
| Flash on the second curtain | Module `motion_blur`, control `flash` | Sharp image at the end of the blur path. |
| Film border, perforation, edge lettering, contact sheet | docs/24, docs/31 | Export in the gallery ("Mit Filmrand teilen"), not part of the look. docs/33 F8 (`edge-print`) is covered by it. |
| Dye fading | Module `aging`, controls `fade`, `fade_light`, `yellowing` | docs/33 F6 is covered by it. |

Also present and therefore not in this plan: wet plate (`collodion`), cyanotype, lith print, toning (selenium, sepia, iron blue), autochrome, infrared, Sabattier, solarization, bleach bypass (`silver_retention`), cross processing, expired film, multiple exposure, light leaks, instant film chemistry, projection, scanner, dust and scratches, paper texture, reticulation, uneven development.

## 3. New effects

12 new effects in three groups. Column **Card** is the value that the look card checkbox sets (`SpecialEffects.ALL`). **VF** = viewfinder: `same` (identical to the photo) or `approx`.

### 3.1 Print and printing processes

| # | Module id | German label | Hook / order | Card | VF |
|---|---|---|---|---|---|
| P1 | `alt_print` | Edeldruck | `print.color` 440 | `alt_print.amount` 1, `kind` platinum | same |
| P2 | `gum_print` | Gummidruck | `print.color` 460 | `gum_print.amount` 1 | same |
| P3 | `gravure` | Heliogravüre | `print.color` 470 | `gravure.amount` 1 | same |
| P4 | `halftone` | Rasterdruck | `aging.color` 150 | `halftone.amount` 1, `kind` magazine | approx |
| P5 | `screen_print` | Siebdruck | `aging.color` 160 | `screen_print.amount` 1 | approx |
| P6 | `hand_color` | Handkoloriert | `print.color` 520 | `hand_color.amount` 0.7 | same |
| P7 | `daguerreotype` | Daguerreotypie | `print.color` 480 | `daguerreotype.amount` 1 | same |

**P1 `alt_print` – noble metal and iron-silver prints.**
- Physics: the image is metal (platinum, palladium) or silver from iron salts (salt print, Van Dyke brown). It is embedded in the paper fibres, not in a gelatin layer. Result: a very long tonal scale with a soft shoulder, low Dmax (about 1.3 to 1.7) and a matte surface.
- Colour by kind:
  - platinum: neutral to cool black
  - palladium: warm brown-black
  - salt print: red-brown
  - Van Dyke: dark brown
- Method like `cyanotype`: Y of the output → density of the positive → contact-print curve (shoulder, Dmax per kind) → colour by Beer–Lambert between paper white and metal colour per channel.
- Controls:
  - `amount` 0…1
  - `kind` enum: platinum, palladium, salt, vandyke
  - `contrast` 0.5…2, default 1
- The paper white per kind is slightly warm (natural paper, no optical brightener).
- Built: alt_print, this commit. Kinds as the live number `kind` 0 … 5 (platinum, palladium, salt, vandyke, kallitype, chrysotype; live controls cannot be enums, a fractional value mixes two neighbours); curve slope k = contrast / Dmax of the kind.

**P2 `gum_print` – gum bichromate.**
- Physics: pigment in gum arabic, hardened by light. Each coat holds only a short tonal range. Unhardened gum washes off unevenly, with coarse, painterly edges and brush marks.
- Method:
  - Tonal scale: 1 to 3 coats, each a soft step function with its own pigment colour and offset. The sum gives a short scale with a few steps.
  - Brush marks: low-frequency directional noise (integer hash, like `uneven_dev`), anisotropic along `angle`. It modulates the pigment coverage.
  - Washed-off edges: coverage falls where the noise is under the local tonal threshold.
- Controls:
  - `amount`
  - `coats` 1…3
  - `pigment` hue
  - `brush` 0…1
  - `angle_deg`
- Built: gum_print, c666dd2. `kind` 0 … 1 as a live number (0 gum bichromate, above 0.5 bromoil #24). Coat k of n = round(c) carries pigment where L*/100 + 0.25 · brush · s < 1 − (k + 1) / (c + 1), soft step ± 0.5 / (c + 1), c = `coats` unrounded (the steps move smoothly, so the standard-card device test sees the control at 2.25); s = value noise of the core in stroke coordinates (6 mm × 0.6 mm on the film, rotated by `angle_deg`), plus bristle streaks (2 mm × 0.12 mm, faded below ~2 px). Pigment by Beer–Lambert from HSL (`pigment` hue, saturation and lightness by rank), layer thickness 1 + brush · (0.6 s + 0.5 b). Bromoil: one layer, tone 1 − L*/100 with ink grain ± 40 % (40 µm cells, faded in over 1 … 2 px).

**P3 `gravure` – photogravure.**
- Physics: an etched copper plate with aquatint grain, printed in warm black ink on soft paper. Fine irregular ink grain; deep, velvety shadows; the plate mark (the embossed rim of the plate) around the image.
- Method:
  - Aquatint grain: fixed cell noise at `grain_um`. A cell is a resin particle, and ink sits between the cells.
  - Ink density: a curve over Y, shaped by the grain.
  - Plate mark: a slightly darker paper tone and a fine shadow line `margin_mm` inside the frame edge.
- Controls: `amount`, `grain_um` 10…40, `warmth` 0…1, `plate_mark` 0…1.
- Built: gravure, f97e81e. `kind` 0 … 2 as a live number (0 photogravure, 1 collotype #28, 2 rotogravure #29; rounded). Ink density D = Dmax · tanh(x / Dmax), x = −log10 Y; Dmax 1.9 / 1.6 / 1.7 at 20 µm, scaled by (1 − exp(−grain / 10 µm)) / (1 − exp(−2)) (a coarser grain holds more ink, so `grain_um` also acts in small images). `grain_um` is µm on the film (35 mm scale). Grain: aquatint = value noise, collotype = ridges |2n − 1| of value noise at 0.6 × the cell, rotogravure = square cells at 45° whose walls take ink only in the shadows; amplitude faded in over 0.75 … 2 px per cell. Plate mark: bare paper outside 1.5 mm · `plate_mark` from the frame edge, plate tone 0.05 · m inside, shadow line 0.3 · m (exp(−(d / w)²), w = max(60 µm, 1 px)). Ink colour: cool/warm pair per process mixed by `warmth` (rotogravure green to sepia).

**P4 `halftone` – halftone print (newspaper, magazine).**
- Physics:
  - Amplitude-modulated round dots on a rotated screen.
  - Colour: CMYK at the classic angles 15°, 75°, 0°, 45°. Black and white: one screen at 45°.
  - Dot gain (the ink spreads in the paper), paper white, a small register error between the inks.
- Method: classic clustered-dot screen. For each ink, the coverage is computed from the colour of the output (simple CMY separation with grey component replacement for K). Then the dot shape is thresholded in the rotated screen cell, anti-aliased with `fwidth`. Rosette patterns come from the physics; no blue-noise masks and no error diffusion (those are patented in variants, §5).
- Hook `aging.color` 150: the print is made from the finished image, after `aging` (100) and before `paper_texture` (200) and `dust` (300). Rule: ink first, then the paper surface, then dust.
- Controls:
  - `amount`
  - `kind` enum: newspaper (B&W, 85 lpi on newsprint), magazine (CMYK, 150 lpi)
  - `lpi` 40…200
  - `dot_gain` 0…0.3
  - `register_um` 0…200
- VF: `approx`, because the viewfinder resolution is lower than the screen. The viewfinder scales the screen up to at least 3 px per cell.
- Built: halftone, 9b14f6c. `kind` 0 … 5 as a live number (0 magazine, 1 newspaper, 2 duotone, 3 mezzotint, 4 lines, 5 comic; rounded), so the card value `halftone.amount` 1 alone gives the magazine kind. The print is 7 × the film frame (cell on the film = 25.4 mm / lpi / 7); `lpi` 0 = typical ruling of the kind (150, 85, 133, 120, 65, 50), otherwise 40 … 200. Round dot (hole above 50 %, blended over 0.4 … 0.6), line band or mezzotint threshold of the core value noise, 1.5 px ramp; inks overprint multiplicatively; dot gain scales with lpi / lpi of the kind. `register_um` shifts the screens only (a hook sees one image point, no colour fringes at edges). A screen below 3 px per cell is enlarged to 3 px in the photo as well (otherwise `lpi` and `register_um` would do nothing in small images), so the viewfinder runs the same computation: `viewfinder: same` instead of `approx`.

**P5 `screen_print` – screen print.**
- Physics:
  - Two or three flat spot inks through stencils. Each ink covers or does not cover.
  - Coarse halftone or hard tonal separation.
  - Visible register shifts between the colours.
  - Slightly uneven ink layer with mesh texture.
- Method: tonal separation of Y into `inks` levels (with a soft edge `softness`). Each level is mapped to a spot ink from a small set of hue controls. Then register offset per ink and mesh texture (fine square grid, very low contrast).
- Controls: `amount`, `inks` 2…3, `hue_1` … `hue_3`, `register_um`, `softness`.
- Built: screen_print, this commit. Stencil k of n carries ink where L*/100 < 1 − k / (n + 1) (soft edge `softness`); nearly opaque inks (0.92) from HSL hues, lightest first. Hue controls are named `hue_first`, `hue_second`, `hue_third` (the generated engine test list does not take digits in control names). Register: stencils 2 and 3 are shifted by `register_um` (µm on the film, 35 mm scale); the module also hooks `scene.light` (order 900) to sample the scene luminance at the shifted place and passes the ratio to `aging.color` (docs/46 §7.4), so the edges of the inks really move. Mottle (value noise, 1.2 mm) and fabric mesh (16.6 µm, faded below ~2 px). `viewfinder: same` instead of `approx`: the sampling works in uv like `misregister`, the mesh fades by itself.

**P6 `hand_color` – hand-coloured black-and-white print.**
- Physics: transparent oil or aniline paints are laid onto a black-and-white print with a brush or cotton. They colour mainly the light areas (the paint is a glaze over the silver), only lightly saturated. The edges are soft and do not follow the outlines exactly.
- Method:
  - Colour source: the colour of the scene at the image point, strongly low-pass filtered. No segmentation, no machine learning.
  - Saturation is reduced (`saturation`) and the colour is shifted by `bleed_mm` along a hash noise (the brush does not hit the edge).
  - Glaze: c_out = c_bw · mix(1, paint, w), where w falls with the density of the print (dark silver hides the paint).
- Requires a black-and-white output (paper or `monochrome`). With a colour film the module does nothing, and the card shows the checkbox disabled with a short hint.
- Hook `print.color` 520, after `autochrome`.
- Open: can a `print.color` module read the scene colour (`scene_tex`) without a new texture? The low-pass needs a mip level of `scene_tex`. If that is not possible, the module needs a prepass, see §6.
- Controls: `amount`, `saturation` 0…1, `bleed_mm` 0…3.
- Built: hand_color, this commit. Answer to the open question: no texture and no prepass. `scene_tex` has one mip level only, and no texture that the print stage binds holds the scene at low resolution in every case (`halation.halo` and `scene_optics.light` exist only while those modules are on). Like `screen_print`, the module also hooks `scene.light` (order 910), samples the scene there with `scene_xyz` and passes the paint transmission to `print.color` (520) in a module variable (docs/46 §7.4). Low-pass: the scene at the corners of a 1.2 mm grid on the film (5 taps per corner, ± 0.35 cell), the four corners blended by smoothstep, like a coarse mip level (20 scene reads per pixel, no ghost copies, exact parity). Bleed: lookup moved by `bleed_mm` along core value noise (4 mm cells). Paint T0 = (rgb + 0.005) / (max(rgb) + 0.005), T = T0^`saturation` (Beer–Lambert). Glaze c · mix(1, T, w), w = `amount` · clamp(1 − 0.04 / Y, 0, 1): the uncoloured surface reflection (Fresnel, about 4 %) keeps the shadows neutral. Defaults `saturation` 0.3 (lightly saturated; the device test `film_standard_modules_change_image` did not see 0.5 → 1 on its small green patch), `bleed_mm` 1. Deviation from the plan: the module does not check the output kind (like `aging`); on a colour output it tints the colour image too, and the checkbox is not disabled for colour films (the card has no such state; open for the user). Built (look card): the checkbox cannot be switched on while the film is a colour film and the output is not black-and-white paper; the row shows the hint "Nur mit Schwarzweißfilm oder -papier". The shader is unchanged, this commit.

**P7 `daguerreotype`.**
- Physics:
  - Silver-mercury image on a polished silvered copper plate. The plate is sensitive mainly to blue. The image is mirror-reversed (no negative in between).
  - The image highlights are fine diffuse silver-mercury particles. The shadows are the bare mirror, which reflects a dark room and therefore looks black-blue.
  - Old plates show tarnish: a halo of blue, purple and orange thin-film colours that grows from the edge of the mat.
- Method:
  - Sensitivity: reuse the blue weighting of `collodion` (`ortho`). Text and code are shared through a common helper; do not copy them.
  - Tone: cool, neutral silver with blue-black shadows.
  - Mirror reversal: `mirror` switch. Off by default, because a reversed photo confuses in the gallery.
  - Tarnish: thin-film colour from an optical path difference that grows towards the edge (formula of the interference colour of a thin film, own implementation). Only a narrow band at the edge, controlled by `tarnish`. Not as rings over the image: this is not a repeat of `newton`.
- Controls: `amount`, `tarnish` 0…1, `mirror` bool.
- Built: daguerreotype, this commit. Sensitivity S = dot(w, c) on the output with the blue weights of `collodion` (ortho 0) from the shared helper (`PLATE_W_BLUE` in `film_common.glsl`, `plate_weights` in `lab/nlglab/effects/plate.py`). Image mix(mirror (0.010, 0.013, 0.022), silver (0.78, 0.80, 0.82), S). Tarnish: relative film thickness t = `tarnish` · exp(−e / 0.12) · (0.75 + 0.5 n), e = distance to the frame edge over the short half side, n = value noise in 2.5 mm cells; OPD = 0.4 µm · t, R = 1 − 0.6 sin²(π OPD / λ), mean over λ · (0.95, 1, 1.05), λ = 0.610 / 0.550 / 0.465 µm, absorption 1 − 0.25 t. Controls `amount` (0 = off), `tarnish` (default 0.3). Open: the `mirror` switch is not built. A module cannot mirror the image (earlier remapping, bloom and depth effects would be misplaced); it belongs to the output orientation. The user decides whether and where (same question as F1 `redscale`).

### 3.2 Film and development

| # | Module id | German label | Hook / order | Card | VF |
|---|---|---|---|---|---|
| F1 | `redscale` | Redscale | `exposure.light` 150 | `redscale.amount` 1 | same |
| F2 | `preflash` | Vorbelichtung | `exposure.sum` 150 | `preflash.ev` −3 | same |
| F3 | `two_color` | Zweifarbenfilm | `print.color` 430 | `two_color.amount` 1 | same |
| F4 | `aging` (new control `silvering`) | Silberspiegel | `aging.color` 100 | not on the card (control of `aging`) | same |

**F1 `redscale` – film exposed through the base.**
- Physics: the film is loaded the wrong way round. Light first passes the base and the anti-halation layer, then the red-sensitive layer, then green, and the blue layer last. The yellow filter layer sits between blue and green. Result:
  - The red layer gets almost all the light.
  - Green gets less.
  - Blue gets almost nothing.
  - The whole image tips to red, orange and yellow.
  - The image is mirror-reversed.
- Method: in `exposure.light`, a fixed attenuation per layer. The light reaching a layer = light × transmission of all layers in front of it. The transmissions per layer are given as constants in the README with their derivation. Optional anti-halation absorption as an extra factor.
- Controls:
  - `amount` 0…1 (blend between normal and reversed loading)
  - `ev` 0…+3 (photographers expose 1 to 3 stops more to reach the green layer)
  - `mirror` bool, default off
- Note: before building, read the physics of `exposure.light` and `scene.layers` (lateral CA fills per-layer light). `redscale` must work on the per-layer light, not on the colour.
- Built: redscale, 54b35b4. Per band (linear sRGB R, G, B as proxy for the bands of the three layers) the light is scaled by k = 2^(amount · (log2 T + ev)), T = transmission in front of the layer reversed / normal (README: red −0.63, green −1.66, blue −9.5 EV); linear in the light, so it acts the same on each layer light of the lateral CA. `ev` default 1. `mirror` not built (open): a mirror in `scene.light` misplaces the bloom of `scene_optics` and the later remapping and depth modules; it belongs to the output orientation (mirrored EXIF orientation in the development, mirrored viewfinder), outside the module.

**F2 `preflash` – pre-exposure (flashing).**
- Physics: a short, even exposure before or after the picture adds a constant H to every point. Shadows get above the toe of the curve and show detail; contrast in the shadows falls. A classic technique for high-contrast scenes.
- Method: in `exposure.sum`, H += H_mid · 2^ev per layer, with an optional colour of the flash light (`light_cct_k`, as in `light_leak`).
- Controls: `ev` −6…0 relative to middle grey (off = module off), `light_cct_k` 2500…6500.
- Built: preflash, this commit. On switch `amount` 0…1 (default 0 = off; `ev` default −3), H_flash = exposure of the flash light through `expose()`; `light_cct_k` default 5500, expert. Not yet on the look card: the slider in the exposure section needs more than a small change outside the module folder (own row in LookCardUi, LookSteps, strings, tests); until then the generated standard card in Pro. Built (look card): slider "Vorbelichtung" (`preflash.amount`, 0 … 100 %) in the section "Ton" below "Helligkeit", and while it is above 0 the slider "Belichtung" (`preflash.ev`), this commit.

**F3 `two_color` – two-colour process.**
- Physics: early colour film processes of the 1910s to 1930s used two records, red-orange and blue-green, and printed them in two complementary dyes. Blue and yellow are missing, which gives skin tones and reds in orange-pink, and the sky in cyan-green. The patents of these processes ran out long ago; the plan uses only the physical principle.
- Method:
  - Two records from the per-layer light: the red record, and the green record mixed with some blue.
  - Two dyes by Beer–Lambert: a red-orange dye prints from the green record; a blue-green dye prints from the red record.
  - Output = paper × 10^(−D₁·k₁ − D₂·k₂).
  - Dye spectra as three-channel absorption constants with derivation in the README. No data sheets.
- Controls: `amount`, `balance` −1…1 (which record is denser).
- No brand name in label or texts ("Zweifarbenfilm", "two-colour film").
- Built: two_color, this commit. Records from the output instead of the exposure: red record = c.r, blue-green record = 0.7 · c.g + 0.3 · c.b (each output channel is the positive of one layer record). A per-pixel `expose()` of grey as the record reference would contain the user EV, so EV would cancel out of the print. D = −log10(record) ± 0.15 · balance; dyes K_RO = (0.05, 0.80, 0.90), K_BG = (0.95, 0.20, 0.10), K_RO + K_BG = 1 (grays stay neutral).

**F4 `silvering` (new control in `aging`) – silver mirroring.**
- Physics: old black-and-white prints oxidise. Silver ions migrate to the surface and form a metallic, bluish sheen in the dense areas, strongest at the edge of the print (docs/33 L4).
- Method: in the hook of `aging`, mix the output in dense areas (low Y) towards a cool grey-blue sheen colour, weighted by the distance to the edge and by `silvering`.
- Control: `silvering` 0…1, default 0. It needs no own module, so the look card does not get a new checkbox.
- Built: aging (`silvering`), this commit. Sheen share m = 0.85 · silvering · smoothstep(0.5, 1.5, D) · (0.3 + 0.7 · exp(−e / 0.15)), e = distance to the frame edge over the short half side; lab output digest unchanged at silvering 0. No permanent parity case: `lab/tests/test_module_parity.py` rejects new cases of existing modules (frozen copy); a temporary case matched on the emulator. The Pro card of `aging` (hand-written, `LookModules.kt`) does not show the control yet. Built: slider "Silberspiegel" in that card, this commit.

### 3.3 Capture

| # | Module id | German label | Where | Card | VF |
|---|---|---|---|---|---|
| C1 | `trichrome` | Dreifarbenauszug | capture mode + `multi_exposure` path | not on the card (capture mode, like "Lang") | approx |

**C1 `trichrome` – three-colour separation over time.**
- Physics: early colour photography took three black-and-white exposures one after another, through a red, a green and a blue filter. They were combined later. Static parts are in correct colour. Anything that moved between the exposures (water, leaves, clouds, people) shows colour ghosts in red, green and blue.
- Method:
  - Capture: three raw frames at a selectable interval (`interval_s` 0.2…2 s), aligned globally like in docs/25 (shift from `merge.cpp`).
  - Combination: per pixel, the red layer exposure comes from frame 1, green from frame 2, blue from frame 3.
  - The path is like the multiple exposure: the caller supplies the per-layer scene light as an external texture (`multi_exposure.sum` already has the slot). Check whether this slot can be reused or whether the two modes share it; they cannot run at the same time.
- Bigger work than a shader module: capture in `core/camera`, a mode chip in the viewfinder, merge in the engine. The viewfinder shows only a hint ("3 Aufnahmen"), not the effect live.
- Built in this wave (user, 11.12.2026). The capture part is written so that the burst modes of wave 3b (§11.4) can use it: a common "burst capture" with N frames, interval and global alignment, and a per-mode combination step.
- This is the second capture mode next to "Lang". With the separation (§8) both can become a part of the look.
- Design (batch G, 12.12.2026). The look card row (lead decision for batch G, instead of a mode chip) switches the capture: while `trichrome.amount` > 0 in the look, the shutter takes a burst.
  - **Burst capture (shared with #41–45).** `BurstPlan(frames, intervalS)` in `Capture`. The camera takes the trigger frame from the ring buffer and then N − 1 trailing frames from the running raw stream (`ViewfinderCamera.captureBurst`, new argument `extraIntervalNs`: a trailing frame is kept only if it starts at least one interval after the previous kept frame; 0 = the old consecutive frames). Without a ring buffer (raw only on request, e.g. the emulator) N single raw captures (`captureDng`) at the interval. No new camera session, no MANUAL_SENSOR: the frames have the exposure of the auto mode, so it also runs on the emulator. HDR, long exposure and multiple exposure are off for a burst.
  - **Alignment.** After the capture, every further frame is shifted globally onto the first in Bayer space (`align_burst_dngs` in `merge.cpp`: `global_shift` on the quad pyramid as in the merge, shift in whole quads so the CFA stays, written with `write_merged`). Without alignment no change of the motion: only the camera shake goes.
  - **Frames to the engine.** Frame 1 is the photo DNG. Frames 2 … N stay next to it as `<photo>_t<k>.exp` and are listed in the recipe under `exposures` (the existing field of the multiple exposure; deletion and leftovers already handle it). Development and darkroom add them as further exposures (`OffscreenRenderer::add_exposure`), as for the multiple exposure. A burst frame is developed with the meter scale of the main exposure, not metered on its own (`burst_shares_meter`): a different metering per frame would tint the whole image.
  - **Per-frame inputs.** The further frames go into the existing external texture `multi_exposure.sum` (no new texture, budget stays 19/19). `MultiExposure::record_add` gets per-frame weights (push constant after the uv mapping: layer weights r, g, b and a flag "time of the main exposure"). While the multiple exposure is selected, every frame has weight (1, 1, 1) as before. Otherwise the texture holds a burst: frame k + 1 goes only into layer k + 1 (green record from frame 2, blue record from frame 3), exposed with the time of the main exposure (`f.recip.z`, the time uniform of `multi_exposure` is 0 while it is not selected). The rule lives in `burst_frame_weights` (`modules/multi_exposure`), so develop, darkroom and the device tests use the same one. The two modes cannot run together.
  - **Module.** `trichrome`, hook `exposure.sum` order 120 (after `multi_exposure`, before `preflash` and `light_leak`), reads `multi_exposure.sum`. H′ = mix(H, (H_r of frame 1, H_g of frame 2, H_b of frame 3), amount). Off (identity) when amount = 0, when the multiple exposure is selected or when fewer than two further frames are bound. Controls: `amount` 0…1 (live), `interval_s` 0.2…2 s (live; only the capture reads it).
  - **Lab.** The frame sequence is the existing input `render(exposures=…)` (`u["extra_scenes"]`), exposed with the time of the first frame. Parity: cases with two further frames (the chart moved sideways by 6 and 12 px, written per case as `exposures` in parity.json; `check_parity` adds them before the set's own), and the single-frame case (no further frames: identity, exact).
  - **Viewfinder.** `approx`: the live image is the static scene (identity, `trichrome_exposure_sum_viewfinder`). A static scene looks the same in the photo; the fringes come only from motion between the frames. The hook system has no history of live frames and there is no free texture for one.
  - **Texture budget.** 19/19, unchanged.
- Built: trichrome, infrastructure 82b5941, module this commit. 3 frames, `interval_s` 0.5 s by default. Parity frames: the chart moved right by 6 and 12 px. On the emulator (no ring buffer) the burst is 3 single raw captures; a static scene gives the same image as a single frame.

## 4. Look card

- Section "Spezialeffekte" gets 9 new checkboxes: P1 to P7, F1, F3. F2 `preflash` goes to the section of the exposure controls, as a slider. F4 is a control of `aging`. C1 is a capture mode.
- 20 + 9 = 29 checkboxes are too many for one list. The interim solution until docs/51 is sub-headings in the section: "Optik", "Film", "Abzug & Druck", "Präsentation". The final structure comes with the separation (§8).
- Labels German and English in the `module.yaml`, as before.
- Built: look card sub-headings, this commit (12.12.2026). `EffectGroup` in `SpecialEffects.kt`: Optik (lens and scene: haze … zoom_burst), Film (film and plate, including development faults: collodion, daguerreotype, infrared, redscale, solarization, autochrome, two_color, reticulation, uneven_dev), Abzug & Druck (lith, alt_print, gum_print, gravure, cyanotype, hand_color, halftone, screen_print, instant_chem), Präsentation (scanner, projector). In addition, an enabled effect shows up to three extra controls of its module below the strength slider (user, 11.12.2026: "Mitte schützen" of the zoom effect was missing); list in docs/48 §3. `preflash` is a slider in the section "Ton" below "Helligkeit"; `aging.silvering` is a slider in the `aging` card (Pro, "Bausteine"). `hand_color` cannot be switched on with a colour film unless the output is black-and-white paper (hint on the row).

## 5. Only after a patent check (not built in this wave)

These are good effects, but there are patents in the area of computational photography. Each one gets a check like docs/39 before anything is built. If the check is clear, it goes into a later wave.

| Effect | Why good | Possible risk |
|---|---|---|
| Direct flash (on-camera flash, "party flash") | Strong analog point-and-shoot look: bright foreground, dark background, hard falloff by 1/d² from the depth map | Relighting with depth maps is a patented area (portrait light, synthetic flash) |
| Polariser | Classic landscape filter: darker blue sky at 90° to the sun | Sky detection and sky editing are patented in variants |
| Soft-focus lens (spherical aberration) | Bright halo around a sharp core, portrait look | Close to the existing `glow`; check for overlap and patents |
| Miniature / tilt look | Popular, uses the depth map | Close to field curvature, which was removed for patent reasons (AGENTS.md). Build only if the check clearly separates it |
| Blue-noise or error-diffusion halftone | Finer halftone without rosettes | Several patents on masks and variants. P4 deliberately uses only the classic clustered-dot screen |

## 6. Later (needs a texture slot)

- **Diffusion under the enlarger.** A diffuser under the enlarger lens spreads the light of the thin parts of the negative into the dense parts. On the print, the shadows glow darkly into the highlights: the opposite of a diffusion filter on the camera. This needs a blur of the negative at print time, so a prepass with a texture. The budget is 19 of 19 (docs/46 §8). It becomes possible only when textures are merged (spec §5.5). The same applies to P6 if the scene colour cannot be read without a texture.

## 7. Deliberately not included

| Effect | Why not |
|---|---|
| Newton rings | Built in docs/47, removed 9.12.2026: the circles were not liked |
| Fingerprints, water damage, chemical stains, coffee rings | Damage without a look; they disturb more than they add |
| Film gate weave, flicker | Video effects, a still photo shows nothing of them |
| Kaleidoscope, mirroring, glitch, pixel sorting | No analog cause |
| Brand looks (named film stocks, named printers or instant films) | Brand names are not allowed (docs/24 §2); the film presets cover the looks |
| Toy camera (plastic lens) as a module | It is a combination of existing modules (vignette, `glow`, `light_leak`, `fringe`). It becomes an effect recipe with the separation (§8), not a module |
| Day for night | Combination of `filter`, `core.ev` and `split_tone`: a recipe, not a module |

## 8. Link to the separation (docs/51)

- Effect recipes: several effects with values under one name ("Spielzeugkamera", "Amerikanische Nacht", "Zeitungsdruck"). This wave builds only modules. The recipes come with docs/51.
- Capture modes "Lang" and "Dreifarbenauszug": with the separation they can become part of an effect stack (a look then says "taken as a 2 s long exposure"). This affects the capture, not only the rendering, and is decided in docs/51.
- Film border (docs/31) as part of the look instead of only as an export: also docs/51 (layer "Präsentation").
- Sharing: all new modules are normal modules with `<module>.<control>` names. Format 3 (`nlg.preset-share/3`) carries them without a change.

## 9. Order of work

| Step | Content | Why first |
|---|---|---|
| 1 | P1 `alt_print`, F2 `preflash`, F4 `silvering` | Small, pure shader, pattern of `cyanotype`; low risk |
| 2 | F1 `redscale`, F3 `two_color` | Work on the per-layer light; needs a careful read of `exposure.light` |
| 3 | P4 `halftone`, P5 `screen_print` | Screens and viewfinder approximation |
| 4 | P2 `gum_print`, P3 `gravure`, P7 `daguerreotype` | Procedural textures, more tuning with the user |
| 5 | P6 `hand_color` | Open question about the scene colour (§3.1) |
| 6 | Look card sub-headings (§4) | When most checkboxes exist |
| 7 | C1 `trichrome` | Capture work, biggest step |

For each module:
- Done when docs/46 §7.12 holds: generator `--check` green, lab tests, exact parity case, README, labels, card entry.
- Each module is a separate local commit.
- Viewfinder check on the emulator. A Pixel check only if the user asks for it.

Tuning of the defaults (card values) is done together with the user on the reference photos (branch and night, memory).

## 10. Decisions (user, 11.12.2026)

1. List §3: approved; in addition 50 further effects (§11).
2. Mirror reversal (P7, F1): off by default.
3. C1 `trichrome`: built in this wave.
4. Look card: sub-headings as the interim solution (§4).

## 11. Wave 3b: 50 further effects (candidates)

Same selection rules as §1. Each entry is a candidate with one line of physics. Before a batch is built, it gets a detailed section like §3 (controls, method, card value), and the user approves it. **Size**: S = shader only, a few hours; M = own method or several kinds; L = capture or larger engine work. **Where**: new module, or a new `kind`/control of an existing one (this keeps the look card short). Entries marked ⚖ need a patent check first (§5).

### 11.1 Lens, filters, atmosphere

| # | German label | What it simulates | Where | Size |
|---|---|---|---|---|
| 1 | Vaselinerand | Grease smeared on a filter, centre clear: the edge smears in the direction of the strokes; optional colour (spot filter) | new `edge_smear`, `scene.light` | M. Built: edge_smear, this commit. |
| 2 | Didymium-Filter | Rare-earth glass with a notch near 580 nm: reds and oranges get cleaner ("autumn filter") | `filter`, new kind `didymium` (transmission from the absorption bands, own curve) | S. Built: filter preset `didym` (13.12.2026), this commit: kind `kurve` with an own curve (the schema of `filter` is frozen), values in `creative.json`, read by `Pack::filter_transmission`. |
| 3 | Infrarot S/W | Black-and-white infrared film: foliage white (Wood effect), sky black, glow without anti-halation layer | `infrared`, new kind `bw`; glow via `halation` with `anti_halation` off | M. Built: infrared (`kind` 1), this commit. Built: the glow (`glow`, 13.12.2026), this commit: `halation` takes share 0.25 and radius 230 µm of a film without anti-halation layer while kind 1 is on. |
| 4 | Lichtstrahlen | Crepuscular rays: light scattered in haze along rays from a bright source; radial streaks of the highlights only | new `light_rays`, `scene.light`, reads `scene.depth` for the haze | M. Built: light_rays, this commit. |
| 5 | Fischauge | Fisheye projection (equisolid), circular image with a black outside or full-frame crop | `distortion`, new kind `fisheye` | S. Built: distortion (`kind` 1 full frame, 2 circular), this commit. |
| 6 | Schwenkobjektiv-Panorama | Swing-lens panorama camera: cylindrical projection, straight horizontals bend | `distortion`, new kind `cylinder` | S. Built: distortion (`kind` 3), this commit. |
| 7 | Shift | View-camera shift: verticals made parallel (manual keystone, no automatic line detection) | `distortion`, new controls `shift_v`, `shift_h` | S. Built: distortion (`shift_v`, `shift_h`), this commit. Every module with an input `orientation` now gets the orientation of the photo (docs/46 §3); `light_rays` has its own input. |
| 8 | Stereo / Anaglyphe | Stereo pair from the depth map, printed as red-cyan anaglyph or as a stereo card | new `stereo`, `scene.light` + presentation | M ⚖ (depth-based view synthesis) |

### 11.2 Film, development, darkroom

| # | German label | What it simulates | Where | Size |
|---|---|---|---|---|
| 9 | Tontrennung | Tone separation with line film: 2 to 4 flat tones (isohelie), with 2 tones pure line film | new `posterize`, `print.color` | S. Built: posterize, this commit. |
| 10 | Tonlinie | Tone-line process: positive and negative in register, exposed under oblique light, gives an outline drawing | new `tone_line`, `scene.light` (needs neighbour samples) | M. Built: tone_line, this commit. |
| 11 | Bas-Relief | Negative and positive slightly shifted against each other: relief look with light and dark edges | new `bas_relief`, `scene.light` | S. Built: bas_relief, this commit. |
| 12 | Strukturraster | Texture screen in contact with the paper during printing: canvas, linen or etching structure in the exposure | new `texture_screen`, `print.ev` | S. Built: texture_screen, this commit. |
| 13 | Gefeilter Negativhalter | Filed-out negative carrier: irregular black border around the print | new `carrier_border`, `aging.color` | S. Built: carrier_border, this commit. |
| 14 | Mordançage | Bleaching that lifts the dark gelatin into veils; the veils shift and leave light, ragged lines | new `mordancage`, `print.color` | M. Built: mordancage, this commit. |
| 15 | Unscharfe Maske (Labor) | Unsharp mask on film in the darkroom: blurred positive mask in register raises local contrast | later, needs a texture slot (§6) | M |
| 16 | Goldtonung | Gold toner: blue-black on neutral paper | `toning`, new toner `gold` | S. Built: metal_toning (`kind` 0), this commit; a module of its own, because the choices of `toning` are frozen (docs/46 §8). |
| 17 | Gold über Sepia | Sepia followed by gold: red-orange tones | `toning`, new toner `gold_sepia` | S. Built: metal_toning (`kind` 1), this commit. |
| 18 | Kupfertonung | Copper toner: red-brown to pink | `toning`, new toner `kupfer` | S. Built: metal_toning (`kind` 2), this commit. |
| 19 | Grüntonung | Two-step toning (iron blue on sepia): green | `toning`, new toner `gruen` | S. Built: metal_toning (`kind` 3), this commit. |

### 11.3 Historic prints and photomechanical processes

| # | German label | What it simulates | Where | Size |
|---|---|---|---|---|
| 20 | Kallitypie | Iron-silver print, brown-black, like platinum but with silver | `alt_print`, new kind | S. Built: alt_print (`kind` 4), this commit. |
| 21 | Chrysotypie | Gold print from iron salts: purple to magenta | `alt_print`, new kind | S. Built: alt_print (`kind` 5), this commit. |
| 22 | Albuminabzug | Albumen paper, gold-toned: glossy, purple-brown, yellowed highlights | new `albumen`, `print.color` | S. Built: alt_print (`kind` 6; albumen paper is a printing-out silver paper like the salt print, so a kind instead of a new module), this commit. |
| 23 | Kohledruck | Carbon print: pigment in gelatin, deep blacks, slight relief, free choice of pigment colour | new `carbon_print`, `print.color` | S. Built: gum_print (`kind` 2; a dichromated colloid pigment print like the gum print, so a kind instead of a new module), this commit. |
| 24 | Bromöldruck | Bromoil: bleached print inked with a brush: soft, painterly, ink grain | `gum_print`, new kind `bromoil` | M. Built: gum_print (`kind` 1), c666dd2. |
| 25 | Anthotypie | Print with plant juice bleached by the sun: pastel, low contrast, colour of the plant | new `anthotype`, `print.color` | S. Built: anthotype, this commit. |
| 26 | Lumen-Abzug | Black-and-white paper exposed in sun without developer: pink, peach and purple tones | new `lumen_print`, `print.color` | S. Built: alt_print (`kind` 7; the lumen print is printed-out silver like the salt print, so a kind instead of a new module), this commit. |
| 27 | Lichtpause | Diazo copy: positive, blue-violet lines on a light ground | new `diazo`, `print.color` | S. Built: anthotype (`kind` 4; the diazo copy forms its image by the same first-order bleach-out law as the anthotype, so a kind instead of a new module), this commit. |
| 28 | Lichtdruck | Collotype: reticulated gelatin grain, continuous tone, postcards around 1900 | `gravure`, new kind `collotype` | M. Built: gravure (`kind` 1), f97e81e. |
| 29 | Rakeltiefdruck | Rotogravure of magazines in the 1930s: square cell screen, sepia or green ink | `gravure`, new kind `roto` | M. Built: gravure (`kind` 2), f97e81e. |
| 30 | Farblichtdruck | Coloured lithographic print from a black-and-white negative (1890s): saturated, slightly unreal colours from few stones | new `chromo_litho`, `print.color` | M. Built: chromo_litho, this commit. |
| 31 | Farbstoff-Umdruck | Dye-transfer print: three separations, very saturated, deep shadows | new `dye_transfer`, `print.color` | M. Built: dye_transfer, this commit. |
| 32 | Linienraster-Farbplatte | Regular colour screen plate (line or grid réseau) instead of the random grains of autochrome | `autochrome`, new kind `reseau` | S. Built: autochrome (`kind` 1 line screen, 2 grid screen), this commit. |
| 33 | Opalotypie | Photo on milk glass: creamy, translucent whites, soft | new `opalotype`, `print.color` | S. Built: opalotype, this commit. |
| 34 | Duplexdruck | Duotone offset print: black plus a grey or brown ink, as in photo books | `halftone`, new kind `duotone` | S. Built: halftone (`kind` 2), 9b14f6c. |
| 35 | Mezzotinto-Raster | Mezzotint screen: random worm-shaped grain instead of dots | `halftone`, new kind `mezzotint` | S. Built: halftone (`kind` 3), 9b14f6c. |
| 36 | Linienraster | Line screen: parallel lines of varying width | `halftone`, new kind `lines` | S. Built: halftone (`kind` 4), 9b14f6c. |
| 37 | Comicdruck | Uniform dots in flat colour areas, as in printed comics | `halftone`, new kind `comic` | S. Built: halftone (`kind` 5), 9b14f6c. |
| 38 | Fotokopie | Electrostatic copy: hard contrast, toner grain, grey streaks of the drum | new `photocopy`, `aging.color` | S. Built: photocopy, this commit. |
| 39 | Spiritusumdruck | Spirit duplicator copy: violet ink, fading towards the end of the sheet | new `spirit_copy`, `aging.color` | S. Built: spirit_copy, this commit. Since 13.12.2026 the fade follows the orientation of the photo (module input `orientation`). |
| 40 | Sofortbild-Transfer | Instant film image transferred onto watercolour paper: colours bleed, patches stay empty | new `image_transfer`, `aging.color` | M. Built: image_transfer, this commit. |

### 11.4 Capture with a burst (uses the burst capture of C1)

| # | German label | What it simulates | Where | Size |
|---|---|---|---|---|
| 41 | Schlitzverschluss | Slow focal-plane shutter: each band of rows is exposed at another time, moving subjects lean | burst mode, row band i from frame i | L. Built: sequence `kind` 0, this commit. |
| 42 | Spaltkamera | Slit-scan (photo finish): one axis is time; moving subjects are stretched, the still background turns into stripes | burst mode, column i from frame i | L. Built: sequence `kind` 1, this commit. |
| 43 | Chronofotografie | Several phases of a movement on one plate, still background exposed once | burst mode, sum of the frames with background weighting | L. Built: sequence `kind` 2, this commit. |
| 44 | Mehrlinsenkamera | 4 or 8 lenses fire one after another: a grid of small frames of one moment | burst mode + presentation | L. Built: sequence `kind` 3 (4 lenses, 2 × 2), this commit. |
| 45 | Fotoautomat | Strip of 4 frames on direct-positive paper, as from a photo booth | burst mode + presentation, direct-positive paper | L. Built: sequence `kind` 4; since 13.12.2026 the photo has the format of the strip. |

Design (batch K, 13.12.2026). One module `sequence` ("Bildfolge") with `kind` 0 to 4, because all five need the same mechanism: a burst and a rule that says which frame lights which place. Physics, formulas and constants: `modules/sequence/README.md`.
- **Fold before the film, no new texture.** The frames are put together in scene light (XYZ), before the film pass. `sequence_fold.frag` draws the share of one frame into the target of the multiple exposure (existing image, RGBA16F). `OffscreenRenderer` then binds this image as the scene. So halation, grain and all other modules see the folded picture. The texture budget stays 19/19. The GPU memory is that of `trichrome`: input, one further frame, target.
- **The sum texture was not enough.** The sum holds exposures H after the film's sensitivity. A position-dependent mask there would give the bands, but halation, prepasses and all modules of the hook `scene.light` would still see frame 1 only.
- **Control.** `interval_s` (0 … 3 s, 0 = off) is the switch, so the module has no `amount`. `trichrome` and the multiple exposure keep their path and their exact output. While `sequence` is on, the frames belong to it.
- **Frames per photo.** Kinds 0 and 1: 7 (the limit 1 + `MAX_TRAILING`), kind 2: 5, kinds 3 and 4: 4. Each further frame costs about 25 MB in memory during the capture and 25 MB in the gallery. The burst takes (frames − 1) × interval. The development holds one further frame at a time. The darkroom keeps the further frames at preview size (1600 px, about 23 MB each), so that a change of the controls can fold them again.
- **Brightness.** The bands would show the drift of the auto exposure between the frames. `align_burst_dngs` keeps exposure time and ISO of the frames in the DNG, and the development scales each frame of a fold to time × ISO of frame 1. `trichrome` stays as it is.
- **Alignment.** One global shift per frame, as for `trichrome`: the shake goes, the movement of the subject stays. If the subject fills most of the picture, the shift can follow the subject.
- **Viewfinder.** Kinds 0 to 2 show the normal picture: a still scene gives the same photo with kinds 0 and 2; for kind 1 the stripes would make framing impossible. Kinds 3 and 4 show the live image in every cell, with the paper of the photo booth.
- **Format.** The cells of kind 3 lie in the normal output frame. Crop, aspect ratio, border and orientation work as always.
- **Strip of the photo booth (kind 4, 13.12.2026).** The photo has the format of the strip, 3.236 : 1, without a black area beside it: vertical in portrait, horizontal in landscape, the frames upright. One place decides it, `PhotoFrame.of` (`core/media`), for the photo, the darkroom, the gallery sheets and the viewfinder. The engine only gets another output format. The format follows from the controls in the recipe, so a new development gives the same format. The long side keeps the pixels of a normal photo (4080 at 12 MP) and counts as 36 mm for the grain. The **chosen aspect ratio** has no effect while the photo booth is on (the header chip says "Strip"); it stays in the recipe and acts again as soon as the kind changes or the module is off. With a multiple exposure the engine switches the sequence off, then the chosen ratio counts. Film borders with a fixed window crop the strip like a panorama; "Image over perforation" and "Lantern slide" (docs/31) show all of it.
- **Not built.** 8 lenses (#44), a smooth slant from more than 7 frames.

### 11.5 Presentation and substrate

| # | German label | What it simulates | Where | Size |
|---|---|---|---|---|
| 46 | Bild über Perforation | Image exposed across the sprocket holes (special back), perforation in the image | film border (docs/31), new kind | M. Built: film border `SPROCKET_35` (docs/31 §2), this commit. |
| 47 | Laternbild | Glass lantern slide: paper mask, binding tape at the edge, often hand-tinted | presentation, combines with `hand_color` | M. Built: lantern_slide (a new module, not a kind of `carrier_border`: opaque paper and tape lie on the finished slide, order 600 instead of 90). The whole photo, uncropped, in mask and tape: film border "Lantern slide" of the gallery (docs/31, 13.12.2026). |
| 48 | Aquarellpapier | Print on watercolour paper: coarse grain, ink sinks into the hollows | `paper_texture`, new kind | S. Built: paper_texture (`kind` 1), this commit. |
| 49 | Japanpapier | Thin fibre paper: visible long fibres, slightly translucent | `paper_texture`, new kind | S. Built: paper_texture (`kind` 2), this commit. |
| 50 | Leinwand | Photo emulsion on canvas: weave structure, slight relief | `paper_texture`, new kind | S. Built: paper_texture (`kind` 3), this commit. |

Built: choice of the paper kinds (#48 to #50) in the hand-written card of `paper_texture` (Pro, "Bausteine"), this commit: chips below the strength, names from the help text of `kind`.

### 11.6 Checked and dropped

Considered during the search and not included:
- **Already covered:** mirror lens (`defocus` with `ring`), soft-focus monocle (`glow`), equidensity film, orthochromatic film (`collodion` `ortho`), sandwich (`sandwich`), stroboscope (`multi_exposure` `intermittency`).
- **Damage without a look:** foxing, cracked gelatin, backing-paper numbers, X-ray fog.
- **No analog cause or no still image:** heat shimmer, film gate weave.
- **A recipe of existing modules, not a module (docs/51):** stand development, super 8.

### 11.7 Order

Wave 3b starts after wave 3a (§9). Suggested batches:
1. New kinds of existing modules (2, 5, 6, 7, 16 to 21, 32, 34 to 37, 48 to 50). Cheap, and the look card gets no new checkbox.
2. Small new print modules (9, 11, 12, 13, 22, 23, 25, 26, 27, 33, 38, 39).
3. Medium modules (1, 3, 4, 10, 14, 24, 28 to 31, 40).
4. Burst modes (41 to 45) on top of the burst capture of C1.
5. Presentation (46, 47) together with docs/51.
6. ⚖ and texture items (8, 15) only after the check or once a texture slot is free.
