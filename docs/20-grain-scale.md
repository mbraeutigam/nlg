# 20 – Grain at Film Scale

As of 04.11.2026. **Note (9.11.2026): Since then engine and app use cell grain `cells-v1` without a grain bank, tiles and mip levels (docs/11 §3.4, docs/39 P4). This document describes the grain bank up to 9.11.2026 and remains as history. Still valid: scale in µm and finding on color layers. Since 24.11.2026 the base strength is 2 instead of 3 (§3). The coupling of the color layers exists in the code (docs/11 §3.5).** Reason: The user found the grain of the film simulations barely visible and without plasticity ("the 3D feel of the grain is missing").

## 1. Finding

| What | Measured | Consequence |
|---|---|---|
| Grain bank in the pack | 256 × 256 texels with **25 µm** per texel, the pixel size of the viewfinder. The model (docs/11) has clouds of ≈ 3 µm and clumps of ≈ 10 µm radius. | Both average away in a 25 µm texel. The bank was white noise: neighboring texels had a correlation of 5%. |
| Scale in engine and viewfinder | One texel per pixel (photo ≈ 9 µm per pixel). Only the spread was enlarged by 25/9. | The grain was almost three times finer than intended, i.e. pixel noise. |
| Color layers | red, green and blue without any coupling (0%) | Colored single-pixel speckles instead of grains |

Pixel noise disappears as soon as you view the photo reduced. On a phone this is almost always the case. Real grain has structure over several pixels and survives the reduction. This structure gives the plasticity.

## 2. Implementation (grain bank, until 9.11.2026)

- **Lab** (`pack.py`, `grain_bank`): Grain bank with **4 µm per texel**, computed tileable (clumps and clouds wrap around the edge). 256 × 256 texels are 1 mm of film. The pack size stays the same. The spread σ(D) now applies at 4 µm. New field `grain.texelUm`. `grain.umPerPx` remains the geometry of the preview.
  - Neighboring texels are now correlated by 67%, at 8 µm distance by 26%, at 16 µm by 7%.
- **Grain size** (`grain.sizeFactor`) now only scales `texelUm`. Before, it also shifted the geometry of the preview (halation, adjacency effects).
- **Engine** (`film_pass.cpp`, `film_common.glsl`): The grain bank has mip levels (2 × 2 averaged, tileable). Each pixel reads the level log₂(pixel/texel), that is, the mean of the grains over its area. The spread thus follows the real spectrum of the grain. If a pixel is smaller than a texel, Selwyn applies (σ ∝ 1/pixel edge).
- **No visible repetition:** When developing, the engine divides the plane into cells of half a tile. Each cell reads the tile at its own random location, with a soft blend in between. The spread does not change. The viewfinder reads only once per layer. There it animates the grain and averages it heavily. This saves power.
- **App packs:** Only the grain of all 19 films is new. Everything else is bit-identical. The pack has a new signature.

## 3. Result on the Pixel

The same photo (Kino Nacht 400, street at night) developed anew, image `assets/20/grain_before_after.jpg`:

- **100%:** The grain has form, with clumps over a few pixels instead of single-pixel speckles.
- **Phone size:** On smooth areas (house wall) the grain is visible, before barely.
- **Stayed the same:**
  - Brightness and color, the mean values agree to the tenth.
  - The time for the grain. The film stage takes the same time with and without grain.

The spread at the 48 µm measuring aperture now corresponds to the data sheet: Warm 400 RMS 4, measured ≈ 0.0045. Before, it was ≈ 0.0067. Fine-grained color films therefore stay restrained, as with real film.

**Base strength 3 (user decision, 04.11.2026):** First, after comparing strength 1 and 2, double applied. At phone size the grain was still too delicate with that. After a comparison of 2×, 3×, 4× and 6× (`assets/20/grain_strengths.jpg`), triple the data sheet now applies (`GRAIN_APP_GAIN` in `lab/nlglab/pack.py`, `grain.strength` in the pack). The "Korn" (grain) control acts relative to it. 1 is this strength. The lab model itself stays with the measured film.

**Base strength 2 (user decision, 24.11.2026):** On 04.11.2026 the user chose triple when the photo still reduced the grain via mip levels. Since 12.11.2026 (docs/41 §7.3) this reduction is missing, and the grain in the photo was about twice as strong. Reason: The user found bright walls "grainy". It was demonstrably the colored grain of warm400 (warm100 without grain: color noise 2.0 instead of 11.5). The new exposure target 0.18 in the viewfinder made it more visible. Comparison on the Pixel (photo NLG_20261124_163442_917, wall at 100%, noise in 8 bit for Y / Cb / Cr):

| State | Y | Cb | Cr |
|---|---|---|---|
| Strength 3 without common share (before) | 14.3 | 8.0 | 11.4 |
| Strength 3 with share 0.7 | 9.9 | 5.9 | 7.7 |
| Strength 2 (chosen) | 8.0 | 5.1 | 6.1 |
| Strength 1.5 | 7.1 | 4.8 | 5.2 |

Strength 2 (`GRAIN_APP_GAIN` in `lab/nlglab/pack.py`) now applies together with the common share of the color layers (docs/11 §3.5). The comparison image is at `lab/out/korn_vergleich_2026-11-24.jpg` (not in the repo).

**Base strength 2.5 (user decision, 02.12.2026):** The user found the grain in photos too weak at strength 2. Lab comparison sheets at 2 / 2.5 / 3 on two real DNGs (indoor wall NLG_20261114_092938_887 and "Ast" NLG_20261111_153519_557), then a check of photos on the Pixel at 2.5, which the user approved. `GRAIN_APP_GAIN` is now 2.5. The packs were re-exported and re-signed, only `grain.strength` changed (2.0 → 2.5 in all 61 `film.json`). Lab noise on the bright flat wall (8 bit, background σ = 16 px removed):

| Film | Strength | Y | Cb | Cr |
|---|---|---|---|---|
| warm400 | 2 | 6.4 | 1.9 | 2.1 |
| warm400 | 2.5 (chosen) | 7.9 | 2.4 | 2.6 |
| warm400 | 3 | 9.5 | 2.8 | 3.1 |
| warm800 | 2 | 9.3 | 2.9 | 3.2 |
| warm800 | 2.5 (chosen) | 11.5 | 3.6 | 4.0 |
| warm800 | 3 | 13.7 | 4.3 | 4.8 |
| bwneutral400 (Y only) | 2 | 15.0 | | |
| bwneutral400 (Y only) | 2.5 (chosen) | 18.6 | | |
| bwneutral400 (Y only) | 3 | 22.1 | | |

Caveat: the lab shows much less color grain (Cb / Cr ≈ 2) than the Pixel measurement of 24.11.2026 (Cb 5.1, Cr 6.1 at strength 2). The cause is not clear (different wall, JPEG encoding of the app, sensor noise). The module migration (docs/46) did not change the grain amplitude: lab before / after ratio 0.998–1.004 for color films; engine shader, uniform packing and pack grain data are unchanged.

## 4. Open

1. ~~**Coupling of the color layers** as a film value~~ — done on 24.11.2026. The common share (`grain.layerShare`, 0.7) gives more luminance grain and fewer colored speckles, see docs/11 §3.5.
2. **Scanner sharpening** for the "Scan" output: Film scanners sharpen afterwards. This makes real grain crisper in scans.
3. **Strength per output:** Today the base strength 2 applies to all outputs. Tests will show whether prints (softer paper grain) need less.
4. **Verification** of the RMS granularity over density on the device against the lab (docs/11 §6).

## 5. Tests

- Lab: 49 tests on pack and preview. `test_pack_grain_group_uses_donor_bank` now checks that "grain size" only changes `texelUm`.
- Engine native: 65/65 with freshly exported lab data.
- Pixel: viewfinder end-to-end and baking of all pairs from the newly signed pack.
- Comparison on the device: `DevelopCompare` (instrumented, only on call with `-e dng …`) develops a copy of a photo anew per grain strength.
