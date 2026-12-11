# 50 – Effects Wave 3 (Plan)

State of 11.12.2026. Plan only, nothing is built yet. The user approves the list (§7) before the work starts.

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

**P3 `gravure` – photogravure.**
- Physics: an etched copper plate with aquatint grain, printed in warm black ink on soft paper. Fine irregular ink grain; deep, velvety shadows; the plate mark (the embossed rim of the plate) around the image.
- Method:
  - Aquatint grain: fixed cell noise at `grain_um`. A cell is a resin particle, and ink sits between the cells.
  - Ink density: a curve over Y, shaped by the grain.
  - Plate mark: a slightly darker paper tone and a fine shadow line `margin_mm` inside the frame edge.
- Controls: `amount`, `grain_um` 10…40, `warmth` 0…1, `plate_mark` 0…1.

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

**P5 `screen_print` – screen print.**
- Physics:
  - Two or three flat spot inks through stencils. Each ink covers or does not cover.
  - Coarse halftone or hard tonal separation.
  - Visible register shifts between the colours.
  - Slightly uneven ink layer with mesh texture.
- Method: tonal separation of Y into `inks` levels (with a soft edge `softness`). Each level is mapped to a spot ink from a small set of hue controls. Then register offset per ink and mesh texture (fine square grid, very low contrast).
- Controls: `amount`, `inks` 2…3, `hue_1` … `hue_3`, `register_um`, `softness`.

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

**F2 `preflash` – pre-exposure (flashing).**
- Physics: a short, even exposure before or after the picture adds a constant H to every point. Shadows get above the toe of the curve and show detail; contrast in the shadows falls. A classic technique for high-contrast scenes.
- Method: in `exposure.sum`, H += H_mid · 2^ev per layer, with an optional colour of the flash light (`light_cct_k`, as in `light_leak`).
- Controls: `ev` −6…0 relative to middle grey (off = module off), `light_cct_k` 2500…6500.

**F3 `two_color` – two-colour process.**
- Physics: early colour film processes of the 1910s to 1930s used two records, red-orange and blue-green, and printed them in two complementary dyes. Blue and yellow are missing, which gives skin tones and reds in orange-pink, and the sky in cyan-green. The patents of these processes ran out long ago; the plan uses only the physical principle.
- Method:
  - Two records from the per-layer light: the red record, and the green record mixed with some blue.
  - Two dyes by Beer–Lambert: a red-orange dye prints from the green record; a blue-green dye prints from the red record.
  - Output = paper × 10^(−D₁·k₁ − D₂·k₂).
  - Dye spectra as three-channel absorption constants with derivation in the README. No data sheets.
- Controls: `amount`, `balance` −1…1 (which record is denser).
- No brand name in label or texts ("Zweifarbenfilm", "two-colour film").

**F4 `silvering` (new control in `aging`) – silver mirroring.**
- Physics: old black-and-white prints oxidise. Silver ions migrate to the surface and form a metallic, bluish sheen in the dense areas, strongest at the edge of the print (docs/33 L4).
- Method: in the hook of `aging`, mix the output in dense areas (low Y) towards a cool grey-blue sheen colour, weighted by the distance to the edge and by `silvering`.
- Control: `silvering` 0…1, default 0. It needs no own module, so the look card does not get a new checkbox.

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
- This is the second capture mode next to "Lang". With the separation (§8) both can become a part of the look.

## 4. Look card

- Section "Spezialeffekte" gets 9 new checkboxes: P1 to P7, F1, F3. F2 `preflash` goes to the section of the exposure controls, as a slider. F4 is a control of `aging`. C1 is a capture mode.
- 20 + 9 = 29 checkboxes are too many for one list. The interim solution until docs/51 is sub-headings in the section: "Optik", "Film", "Abzug & Druck", "Präsentation". The final structure comes with the separation (§8).
- Labels German and English in the `module.yaml`, as before.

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

## 10. Questions for the user

1. Is the list in §3 right? Remove or add effects before the start.
2. P7 and F1: mirror reversal is off by default. OK?
3. C1 `trichrome`: build it in this wave or move it to after the separation?
4. Look card: sub-headings as the interim solution (§4) OK?
