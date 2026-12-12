# 21 – Photo Size Like the Camera App, Simple Mode and One Entry per Film Simulation

As of 04.11.2026, implemented at the user's request ("work through everything").

## 1. Zoom at full sensor resolution: not possible on the Pixel

The goal was to fetch the raw at full sensor resolution from about 1.5×. The Pixel camera does this at 2× (center of the 50 MP sensor instead of upscaling the 12.5 MP raw). The check on the Pixel 11 Pro used `MaxResProbe` (instrumented, only on call with `-e probe maxres`):

| What | Result |
|---|---|
| `dumpsys media.camera` | The main sensor has raw 8160 × 6128 (24 fps) in the tables for full resolution, `android.sensor.pixelMode` is a request key. |
| Capability `ULTRA_HIGH_RESOLUTION_SENSOR` | missing on the logical camera and on all three modules |
| `SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION` for a third-party app | no raw sizes, empty on all modules |
| Session with raw 8160 × 6128 and `SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION` | rejected by the camera |
| Number of raw streams per session | 1 (ring buffer and full resolution would only have worked alternately anyway) |

On the Pixel, full resolution stays reserved for the manufacturer's own camera app. NLG continues to upscale zoomed photos to the fixed size in linear light. If another device reports the capability, `MaxResProbe` shows it immediately.

## 2. Photo size from a 4:3 frame

Until now a fixed pixel count applied, about 12 MP. Depending on the format, the edges therefore differed from the camera app (3:2 gave 2828 × 4243). Now every size level has a reference frame in 4:3. The app crops the format from it, like a phone camera:

| Level | Frame | 4:3 | 3:2 | 1:1 | 16:9 |
|---|---|---|---|---|---|
| 12 MP (default) | 4080 × 3072 | 4080 × 3072 | 4080 × 2720 | 3072 × 3072 | 4080 × 2295 |
| 8 MP | 3264 × 2448 | 3264 × 2448 | 3264 × 2176 | 2448 × 2448 | 3264 × 1836 |
| 4 MP | 2304 × 1728 | … | | | |
| 2 MP | 1632 × 1224 | … | | 1224 × 1224 | |

- The size applies at every zoom and every lens. The app upscales smaller crops (docs/20 and commit 67bc8ba).
- **Implementation:**
  - `Resolution(frameLong, frameShort)`, unchanged in the recipe as the name of the level.
  - `Developer.Output.frameLong/frameShort` (JNI fields 8 and 9) → `nlg_develop_request.frame_long/short` → `output_size(…, frame_long, frame_short)`. Without a frame, `megapixels` applies as before.
- **Checked on the Pixel:** A 3:2 photo comes out at 2720 × 4080.

## 3. One entry per film simulation

The preset bar shows each simulation once, 13 instead of 19 entries (`FilmFamilies`, `FilmLibrary.carouselFilms`):

- **Families:** Films whose name differs only in a pure number at the end: Warm 200/400/800, Grün 200/400, Orange 200/400, S/W warm 100/400. The bar shows the representative, the 400. Kino Tag 200 and 500T are different films and stay separate.
- **Variants:** The ID is that of another film with a suffix, e.g. `cinemanight400-halo`. Variants are not in the bar. In Simple Mode they correspond to the base film with the "Leuchten" (light sources) control. In the Factory's full mode all films remain selectable.
- **Selected member:** If you select another member, e.g. Warm 800 in the Factory, the entry carries its name. Swiping across it does not select anew.

## 4. Simple Mode of the Presets Factory

One card instead of five tabs (rebuilt on 05.11.2026 on request: compact, a few fixed steps instead of controls and card grid). Three sections, per row the label on the left, the value on the right. A tap on the row unfolds the steps below it. Only one row is open at a time. The Factory remembers the mode last used. On the first opening it is Simple Mode.

| Section | Row | Steps | Sets |
|---|---|---|---|
| Film | Film | one per simulation (family name) | Film with default output (`switchFilm`: light, filter, blocks stay) |
| | Empfindlichkeit (sensitivity) | e.g. 160 · 400 · 800, only for families | Member of the family |
| | Wärme (warmth) | −5 … +5 (20 mired each, ±100 mired). Not for black-and-white paper. | Scan: lab filtration yellow (0.35 CC per mired). Print: blue printing light (0.14 points per mired). Slide: the same filtration as a color filter in the light of light table or projector (result per channel times 10^(0.01·CC)). It takes effect without rebaking, like the quick access. |
| Korn und Licht (grain and light) | Korn (grain) | Aus (off) · Wenig (little) · Normal · Mehr (more) · Stark (strong) (0 · 0.5 · 1 · 1.5 · 2) | `grain` (relative to the base strength 3, docs/20) |
| | Leuchten (light sources) | Aus · Wenig · Normal · Mehr · Stark (0 · 0.5 · 1 · 2 · 3) | `halation` |
| Ton (tone) | Helligkeit (brightness) | −1 · −⅔ · −⅓ · 0 · +⅓ · +⅔ · +1 stop | `ev` |
| | Kontrast (contrast) | −2 … +2 (factor 0.7 · 0.85 · 1 · 1.2 · 1.4) | `contrast` |
| | Charakter (character) | Frisch (fresh) · Gealtert (aged) · Lichtleck (light leak) | Aging and blocks. Gealtert = "Zimmer, 10 Jahre" (room, 10 years). Lichtleck = "Handschuhfach, 3 Sommer" (glove compartment, 3 summers) + light leak rear wall + burn in edges (paper only) |

- Values from the full mode that lie between the steps appear on the card as the nearest step (`SimpleSteps.nearest`). A change happens only when you tap a step.
- **"Alle Einstellungen ▸"** (all settings) opens the five tabs with the same state. "‹ Einfach" (simple) before the tabs leads back.
- Values that only the full mode shows (output, cross, light, filter, push, groups, other blocks) stay unchanged. Simple Mode mentions them with "+ Anpassungen aus allen Einstellungen" (+ adjustments from all settings).
- Test tags: row `simple_row_<name>`, step `simple_<name>_<index>` or `simple_film_<id>`, `simple_speed_<id>`, `simple_character_<name>`.

## 5. Tests

- JVM: `FilmFamiliesTest` (bar, families, variants).
- Engine native: `output_size` with frame (4:3 landscape and portrait, 1:1, 3:2, 16:9).
- Emulator:
  - `PresetFactoryTest.simpleModeBuildsAPreset`: choose Grün, sensitivity 200, Gealtert, Korn "Mehr" (1.5), switch to all settings and back, save.
  - The previous Factory test runs in full mode.
  - `PresetCarouselTest` with the shorter bar: The swipe test drags in the direction with more films, because "+ Neu" is at the end.
  - `CaptureEndToEndTest`: Level 2 MP at 1:1 gives 1224², the same at 1× and 2×.
- Pixel: Photo size 2720 × 4080 at 3:2. `MaxResProbe` as in §1.
