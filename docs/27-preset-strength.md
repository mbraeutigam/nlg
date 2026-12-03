# 27 – Preset Strength

Basis: docs/08 §4 (film preview as one shader pass), docs/17 (preset carousel), docs/21 §4 (Simple Mode of the Factory), docs/22 §2 (last look stays).

## 1. Idea

A "Stärke" (strength) control continuously blends the look of a preset between a neutral image (0%) and the full preset (100%). With it, you can tone down a strong film without an individual adjustment of color, contrast and grain in the Factory. Profiles in image editors ("Amount") and the Photographic Styles on the iPhone work in the same way.

- **0%:** neutral image with the same brightness, without film color, gradation, grain or halation.
- **100%:** the preset as before, bit-identical.
- The default is 100%. A value beyond 100% is not possible. Extrapolating beyond the film tips colors and burns out highlights.

## 2. What the strength covers

The strength acts on everything that the **film and the development** do:
- Color and gradation of the film (A, D and B tables)
- Output (scan, print, paper), toning
- Grain, halation, adjacency effects and Sabattier

Blocks of the **capture** stay at every strength, because they belong to the image content, not to the look:
- Graduated filter, light sources (optics), light leak
- Double exposure (ghost image)

Exposure (brightness), shadows and push remain separate controls. The strength does not change the brightness (§4).

## 3. Operation

### 3.1 Preset display in the viewfinder (carousel)

- **Tapping the selected pill** (it already sits in the center) opens a horizontal control 0 … 100% directly above the carousel. Tapping another entry still scrolls that entry into the center (docs/17 §3).
- The control has detents at 25 · 50 · 75 · 100% with a light haptic tick. A double tap resets the control to 100%.
- It closes after ≈ 3 s without touch. It also closes when you swipe in the carousel or release the shutter.
- **Pill:** Below 100% the pill shows the strength small after the name, e.g. "Warm 400 · 70 %". In this way you always see in the viewfinder when the look has less than full strength.
- **Hint** at the top of the image as with brightness and shadows: "Stärke 70 %".
- **Accessibility:** The control uses `setProgress`. TalkBack reads "Stärke, 70 Prozent" (strength, 70 percent).

### 3.2 Simple Mode of the Factory

New row at the very top of the section "Film", directly under "Film":

| Section | Row | Steps | Sets |
|---|---|---|---|
| Film | Stärke (strength) | 25 · 50 · 75 · 100% | `strength` |

For values between the steps (from the carousel or full mode), the row shows the nearest step (`SimpleSteps.nearest`), like the other rows.

### 3.3 Full mode of the Factory and darkroom

- **Factory, tab "Ton" (tone):** continuous control "Stärke" 0 … 100% as the first row.
- **Darkroom:** the same control among the look controls. With it, you can tone down a photo afterwards. The DNG stays unchanged. Only the recipe changes.

## 4. Engine

### 4.1 Neutral reference

For 0% the shader needs a neutral image of the same scene:
- **Input:** scene XYZ as today (`scene_xyz` or `optics_tex` with light sources), plus the capture blocks from §2.
- **Color:** XYZ → output space (sRGB or Display P3) without film matrix.
- **Tone curve:** a gentle, neutral curve with a soft roll-off in the highlights (no hard clipping, because otherwise the blend looks blotchy in the highlights).
- **Brightness:** Middle gray (18% of the scene) gets the same output value in the reference as in the film. The engine measures this value once during baking with a 1-pixel pass of the film (gray field with `ev = 0`). It stores the value as a uniform. In this way the brightness does not jump when you drag the control.

### 4.2 Blending

- In `film.frag` at the end: `out = mix(reference, film, strength)`, The shader mixes in the encoded output (sRGB curve). This acts evenly to the eye across the control travel. Viewfinder and development use the same shader, so the photo looks like the viewfinder.
- At 100% the shader skips the reference entirely (`if (strength < 1)`). This has no extra cost, and the parity with the lab stays unchanged.
- New uniform `FilmSettings.strength` (0 … 1). No rebaking is necessary. The control takes effect immediately, like push or contrast.

### 4.3 Double exposure

The ghost image today lies in the film's exposure space (texture `multi_exposure_sum` of the module `multi_exposure`). For the reference, the engine converts it approximately back to XYZ with the inverse film matrix. The lab comparison in §7 checks how well this fits. If it is not enough, the engine also renders the ghost image once as XYZ.

## 5. Data model

- **Recipe:** `settings.strength` (missing = 1.0). Old photos therefore stay unchanged.
- **XMP and EXIF description** (docs/09 §3.7): The app also writes a strength below 100%, e.g. "Warm 400 · 70 %".
- **Own presets:** store their strength.
- **Remembered look** (docs/22 §2): The strength belongs to the look, so it stays on leaving, unlike brightness and shadows (docs/22 §5).
- **Remembered per film:** If you set Warm to 70%, you find Warm again at 70% on the next switch. Other films stay at their value (default 100%). `LookMemory` stores this as a table film → strength.
- **Film roll** (docs/23): The strength stays fixed for the whole roll, like the film.

## 6. Implementation in steps

1. **Engine:** uniform, neutral reference, middle-gray measurement during baking, blending in `film.frag`. JNI and `Viewfinder.FilmSettings.strength`, development via `settings.strength`.
2. **Model:** recipe, XMP, `LookValues`, own presets, `LookMemory` per film, roll.
3. **Factory:** row in Simple Mode, control in full mode.
4. **Carousel:** control when tapping the selected pill, display in the pill, hint, accessibility.
5. **Darkroom:** control, redevelop.

## 7. Tests

- **Engine:**
  - `strength_full`: 100% is bit-identical to the previous output (lab parity unchanged).
  - `strength_zero`: 0% equals the neutral reference. Middle gray has the same value at 0, 50 and 100% (± 1%).
  - `strength_monotonic`: The distance to the reference grows evenly with the strength.
  - `strength_multi`: With double exposure the ghost image stays visible at 0% (deviation from the film ghost image only in color).
- **JVM:** Recipe and XMP read and write `strength`. `LookMemory` works per film. `SimpleSteps.nearest` works for the strength.
- **Device:**
  - Carousel: Tapping the selected pill opens the control. Dragging to 50% changes the viewfinder image. The pill shows "· 50 %".
  - Photo at 50%: The recipe has `strength` 0.5. The JPEG lies between the photos at 0% and 100%.

## 8. Decisions (7.11.2026, implemented)

- **Remember per film:** in `LookMemory` (`strength_<film>`). An own preset brings its own strength.
- **Operation in the carousel:** Tapping the selected pill.
- **Lower limit:** 0%.
- **Upper limit:** 200% (8.11.2026). Above 100% the shader mixes further away from the reference (`mix` with factor up to 2, in the encoded output, clamped at 0 below). This intensifies the look. Detents in the carousel are every 25%. Simple steps are 25 · 50 · 75 · 100 · 150 · 200%. Test `strength_full_zero_monotonic` runs up to 200%. The distance to the reference keeps growing (200% ≥ 1.5 × 100%).

## 9. Implementation (status 7.11.2026)

- **Engine:**
  - `neutral_color` and `film_with_strength` in `film_common.glsl`.
  - The shader measures the middle gray, not the baking. A gray scene (D65, Y 0.18) goes through exposure, development and output of the film, with the current exposure. This costs only a few more texture accesses below 100%. Exposure and push therefore also act on the reference.
  - In the C interface `neutral` = 1 − strength, so that an empty preset set stays the full preset.
  - JNI has 15 fields instead of 14. Old callers with 14 values get 100%.
- **Double exposure (§4.3):** not yet in the reference. At 0% the ghost image is missing. Below 100% it becomes weaker. Open.
- **Tests:** `strength_full_zero_monotonic` on the Pixel with Warm Scan, Warm Abzug (print), Kinokopie (print copy) and S/W neutral (paper):
  - 100% is bit-identical.
  - Middle gray at 0% differs by at most 2%.
  - Gray stays neutral.
  - The distance is linear (50% exactly in the middle).
- `StrengthTest` (JVM): recipe, old recipes, short form.

**Device (7.11.2026, `Stage3UiTest.strengthSliderFromThePill`):** Tapping the selected pill opens the control. 50% takes effect in the viewfinder. The pill shows "· 50 %". `StrengthTest` covers the recipe with `strength`.
