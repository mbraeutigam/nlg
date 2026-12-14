# 51 – Separating Film and Effects (Concept)

State of 13.12.2026, code at a08625a. The user accepted all six recommendations of §10. All five packages are built: §9.1 to §9.5.
The descriptions of "today" show the state before the packages.

**Question:** Do the stylistic effects still belong in the film presets? Film and effects are two things, but a shared look needs both.

**Short answer:**
- Separate them in the app, not in the file. The name of a control already says to which side it belongs. One table (module → layer) is enough.
- A look stays one flat file in format 3. **No format 4, no migration.** Old photos keep their values and develop to the same image.
- New is one small object: the **effect recipe** (a named set of effect values without a film). It fits any film and can be shared alone.
- The first step is a correction: effects must survive a change of film, filter, light or output. Today most of these changes delete them (§1.3).

**Basis:** docs/46 (modules), docs/48 §3 (effect rows), docs/50 §7, §8, §11.6 (recipes postponed to this document), docs/34 (simple mode), docs/17 (preset bar), docs/27 (strength), docs/31 (film border).

**Paths in this document:** file names without a path are unique in the repository. The most used ones: `FilmState.kt`, `ViewfinderController.kt`, `PresetFactory.kt`, `FactorySimple.kt`, `PresetCarousel.kt`, `MyPresetsScreen.kt`, `PresetSharing.kt`, `Capture.kt` (feature/viewfinder), `DarkroomController.kt`, `FilmDefaults.kt` (feature/darkroom), `SpecialEffects.kt`, `LookCardUi.kt`, `LookCard.kt` (core/lookui), `LookFile.kt`, `UserPresets.kt`, `PresetShare.kt` (core/presets), `Recipe.kt` (core/media).

## 1. Current state

### 1.1 Where effect values live

There are two kinds of effect values, and they behave differently.

| Kind | Where | Examples | Changing it |
|---|---|---|---|
| Live control | `Viewfinder.FilmSettings`, most of them in the map `extra` | all 48 rows of "Spezialeffekte" (`SpecialEffects.kt:50–103`), `dust`, `aging`, `fringe`, `vignette` | acts at once |
| Baked block | `Adjustments.modules` and `moduleValues` (10 selectable modules) | `toning`, `light_leak`, `glow`, `veil`, `diffusion`, `graduated` | film is baked again |
| Baked core field | `LookSpec` (`core.filters`, `core.film_aging`, `core.cross_process`, `LookFile.kt:18–20`) | front filter, expired film | film is baked again |

No field says "this is film" or "this is effect". Film, tone and effects lie side by side in one map.

**Factory films contain no special effect.** The start values of a film (`defaults` in `films/<id>/film.json`) name only `scene_optics`, `lateral_ca`, `halation`, `adjacency`, and for Neon also `matte` and `split_tone`. So the two things are already separate in the data. Only the handling in the app mixes them.

### 1.2 How the values travel

| Station | What happens | Source |
|---|---|---|
| Viewfinder → photo | Look and all controls go into the recipe | `Capture.kt:641`, `Recipe.kt:109–133` |
| Own preset | Film, output, all live controls, blocks in one file | `UserPresets.kt:52–60` |
| Sharing | Same content without internal fields, file or QR code | `PresetShare.kt:68–75`, `189–199` |
| Darkroom | Reads the recipe, shows the same look card, writes all values back | `DarkroomScreen.kt:385` |
| Last look | Same fields in the preferences | `LookMemory.kt:100–131` |

All stations use `LookFile.write` and `LookFile.read`. Format 3 stores every control under `<module>.<control>`. Unknown names are kept (`LookFile.kt:106`, `154–156`).

### 1.3 What is awkward: effects disappear

`FilmState.apply()` bakes the film and then takes the film's own start values. It keeps six values at most (`FilmState.kt:90–91`, `ViewfinderController.kt:746–750`). Whoever does not pass the old values explicitly loses all live effects. The result differs from place to place:

| Action | Live effects (e.g. `projector`) | Blocks, filter, ageing | Source |
|---|---|---|---|
| Film in the look card (simple) | **lost** | stay | `FactorySimple.kt:167` → `FilmState.kt:123–131` |
| ISO gesture, speed in the look card | **lost**, although the comment says "controls stay" | stay | `FilmState.kt:133–145`, merge in `90–91` |
| Film in the preset bar | lost (everything is reset on purpose) | lost | `FilmState.kt:170–177` |
| Dice (simple) | stay | stay | `FactorySimple.kt:121–126`, `205` |
| Filter, light, output, cross, ageing or block (Pro) | **lost** | stay | `PresetFactory.kt:515–525` |
| Block value in "Feinabstimmung" (Pro) | stay | stay | `PresetFactory.kt:563–572` |
| Character in the look card | stay | stay | `FactorySimple.kt:171`, `179–183` |
| Film in the darkroom, same output | stay | stay | `DarkroomController.kt:238`, `FilmDefaults.kt:11–20` |
| Film in the darkroom, other output | **lost** | stay | `DarkroomController.kt:239–241` |

**Concrete cases:**
1. The user sets `lantern_slide` and changes from a colour film to a black-and-white film in the look card: the slide frame is gone. With the dice it would stay.
2. The user sets `halftone` and drags the pill from ISO 200 to 400: the print is gone.
3. In the darkroom a change between two print films keeps the effects. A change to a cinema film deletes them, because the output changes.

**The known bug (lens filter removes the slide frame until Undo)** is the fifth row of the table. The filter chip calls `factoryOnLook`, and that calls `f.apply()` without `then` (`PresetFactory.kt:523`). The same film is baked again, `selectFilmLocked` starts from the film defaults and copies only `ev`, `push`, `contrast`, `grain`, `halation`, `adjacency` (`ViewfinderController.kt:747–750`). `lantern_slide.amount` falls back to 0. Undo restores the whole snapshot including the controls (`PresetFactory.kt:172–176`), so the frame comes back. **Package 1 resolves it** (§9). It does not need the full separation: the cause is the missing hand-over, and light, output, cross and ageing have the same fault.

### 1.4 What else is awkward

- **Finding:** "Spezialeffekte" is one list with 48 checkboxes, each at least 48 dp high (`LookCardUi.kt:269–275`, `838`). That is more than 2300 dp of scrolling. All sections start open (`LookCardUi.kt:293`).
- **Unreachable effects:** `dust`, scratches, `aging` (fade, yellowing), `paper_texture`, `fringe`, `misregister`, and the blocks `light_leak`, `glow`, `veil`, `diffusion`, `graduated`, `toning` exist only in Pro (`LookModules.kt:42–193`, `LookSections.kt:252–288`). Pro is hidden (`AppSettings.kt:141`). So "Verregnete Diaschau" (projector + dust + fading) cannot be set by hand today.
- **No name:** a combination of effects can only be saved together with a film.
- **Name suggestion and "Original":** both ignore special effects (`PresetFactory.kt:694–709`, `LookValues.kt:52–56`). A look with `cyanotype` can be called "Original" in the darkroom.
- **Strength also fades the effects:** `core.strength` mixes the finished image, including `print.*` and `aging.*`, with a neutral reference (`film_common.glsl:415–421`, `film.frag:19–20`). At 50 % a slide frame is half transparent.
- **Size of the QR code:** a preset stores all 225 live controls, also those that are off (`RecipeSettings.kt:31–37`); 164 of them belong to the 48 rows. Estimate for this document (same JSON, Deflate, Base45): about 2600 characters with nothing changed, about 3300 with 40 changed values. The limit of a QR code with error correction M is 3391. Each effect wave brings it closer, and codes of this density are hard to scan.

## 2. Target model

### 2.1 Four layers instead of three

The proposal had film, effects and settings. The code shows a fourth: things that belong to the **capture**, not to the look.

| Layer | Meaning | Who sets it | At a film change |
|---|---|---|---|
| **Film** | Emulsion, development, output medium. Values from measured data; sliders are factors on them | the film | replaced |
| **Settings** (German: Ton) | Exposure, gradation, colour balance, and everything for which a film has a start value | the film sets the start, the user adjusts | as today (§3.1) |
| **Effects** | Style: optics, unusual processes, print, ageing, presentation | the user or an effect recipe | **stay** |
| **Capture** | How the picture was taken | the capture controls | not touched |

**The rule that decides between Settings and Effects** (a test can check it): if any factory film has a start value for a control, it is not an effect. An effect is off for every film. Therefore "effect off" always means the module default, and the same effect values fit any film.

### 2.2 Objects and fields

| Object | Fields | Stored | New? |
|---|---|---|---|
| Film | `film.json` in the pack | assets | no |
| **Effect recipe** (`EffectStack`) | `id`, `name`, `settings` (only the values that are set), `modules`, `variants`, optional `core.filters`, `core.film_aging`; no film, no output, no light | starter recipes as assets, own ones in `filesDir/effects/<id>.json` | **yes** |
| Look (`UserPreset`, `Recipe`, share) | unchanged: film, output, light, all values flat | unchanged | no |
| Label in the look | optional `effects: {id, name, borrowed}` next to `film` | inside the look | yes, optional |

- **The look contains the effect values, not a reference to the recipe.** So a photo, a preset and a shared file never depend on a recipe that someone renames or deletes. The label only serves the display.
- **Recipes are sparse.** They are laid over the values of the current film. This is necessary: `RecipeSettings.fromNamed` fills missing names with the general defaults, not with those of the film (`RecipeSettings.kt:43–56`). A recipe must never go through it alone.
- **Borrowed values.** Some recipes need a value from another layer, for example "Amerikanische Nacht" needs blue shadows. A recipe may contain these and only these: `core.push`, `core.contrast`, `core.brightness_ev`, `grain.strength`, `halation.strength`, `adjacency.strength`, `highlights.amount`, `matte.amount`, `split_tone.*`, `scene_optics.*`, `lateral_ca.*`. Switching the recipe off returns them to the value of the film. Not allowed are `core.ev`, `core.shadows` and the blue filtration: they belong to the quick sliders in the viewfinder and are reset there (`FilmState.kt:259–272`).

**Why not three real objects (film + effect object + settings) in the file?** It would need format 4, a migration of every preset and recipe, a second way to store the same value, and old apps could not read new looks. The benefit for the user is the same as with the table.

### 2.3 Modules by layer (all 86)

L = only in the lab or no own controls in the app catalog (11 modules). B = baked block. The other modules are live.

| Layer | Modules | Number |
|---|---|---|
| **Film** | `core` (only part, see §2.4), `grain`, `halation`, `adjacency`, `irradiation` L, `cross_process` L, `silver_retention` L, `silver_retention_print` L | 8 |
| **Settings** | `highlights`, `split_tone`, `matte`, `preflash`, `scene_optics`, `lateral_ca`, `dodge` B | 7 |
| **Effects · Optics** | `haze`, `ground_fog`, `light_rays`, `prism`, `edge_smear`, `lens_ghosts`, `anamorphic`, `distortion`, `coma`, `motion_blur`, `zoom_burst`, `vignette`, `fringe`, `light_leak` B, `glow` B, `veil` B, `diffusion` B, `graduated` B, `filter` L, `pinhole` L, `starburst` L, `defocus` L | 22 |
| **Effects · Film and plate** | `collodion`, `daguerreotype`, `infrared`, `redscale`, `solarization`, `autochrome`, `two_color`, `reticulation`, `uneven_dev`, `crossover`, `misregister`, `sabattier_film` B | 12 |
| **Effects · Print and press** | `lith`, `metal_toning`, `toning` B, `sabattier_paper` B, `posterize`, `bas_relief`, `tone_line`, `mordancage`, `alt_print`, `anthotype`, `gum_print`, `gravure`, `dye_transfer`, `chromo_litho`, `cyanotype`, `opalotype`, `hand_color`, `texture_screen`, `halftone`, `screen_print`, `photocopy`, `spirit_copy`, `instant_chem`, `image_transfer`, `carrier_border` | 25 |
| **Effects · Ageing** | `aging`, `dust`, `film_aging` L | 3 |
| **Effects · Presentation** | `paper_texture`, `lantern_slide`, `scanner`, `projector` | 4 |
| **Effects · Series** (change the shot) | `trichrome`, `sequence` | 2 |
| **Capture** | `multi_exposure` B, `sandwich` L, `stack` L | 3 |

Sum: 8 + 7 + 68 + 3 = 86. `filter`, `film_aging` and `cross_process` are L, but the app sets them through the core fields of the look.

### 2.4 Controls that are not modules of their own

| Control | Layer | Reason |
|---|---|---|
| Film, output (scan, print, paper, projection), groups and baked values from another film | Film | They choose the measured data |
| Cross-processing | Film | Another development of the emulsion; it also decides which outputs exist |
| `core.push`, `core.reciprocity_amount` | Film | Development and exposure law of the film |
| `core.contrast`, `core.ev`, `core.shadows`, `core.brightness_ev`, filtration, printer points | Settings | Darkroom work for this picture |
| Scene light (`cctK`) and warmth slider | Settings | White balance, depends on the place |
| `core.strength` | Settings, for the whole look | It acts on the finished image. One value per film is remembered (`FilmState.kt:218`) |
| Front filter (`core.filters`) | Effects | §2.5 |
| Expired film (`core.film_aging`) | Effects | §2.5 |
| Long exposure, double exposure, HDR, roll, zoom, focus, bokeh with depth | Capture | Recipe fields `long`, `exposures`, `hdr`, `roll`, `zoom`, `focus`, `bokeh` (`Recipe.kt:121–131`) |
| Picture format | Capture | Setting of the app; only `sequence` has a format of its own |
| Film border | Export | §2.5 |

### 2.5 Unclear cases, decided

| Case | Decision | Reason |
|---|---|---|
| Toning (`toning`, `metal_toning`) | Effects | The toner spectra are physical, but the user chooses the bath. It fits every black-and-white print. The **paper** it needs is the output and stays Film |
| Print processes (`alt_print`, `cyanotype`, `gravure` …) | Effects | They replace the look of the paper but work on the result of any film and output (hook `print.color` or `aging.color`). As outputs they would need measured paper data and would have to be combined with every film |
| `paper_texture` | Effects · Presentation | Structure of the sheet, off for every film. Not tied to an output today |
| Lens effects | Effects | No film sets them. Exceptions by the rule of §2.1: `lateral_ca` and `scene_optics` (bloom), because nearly every film has a start value for them |
| Front filter | Effects · Optics | It sits on the lens and already survives a film change today (`FilmState.kt:119–131`). "Amerikanische Nacht" needs it. A recipe without a filter removes the current one |
| `grain`, `halation`, `adjacency` | Film | Measured per film. The slider is a factor on the film's own value, so "100 %" means something else for each film. Recipes may borrow the factor |
| `vignette` | Effects · Optics | Off for every film. It only stands in another section of the card today |
| `crossover`, `misregister` | Effects · Film and plate | Faults of the development or the printing press, off for every film |
| `preflash` | Settings | A contrast tool in the section "Ton" (`LookCardUi.kt:173`), no visible style |
| `dodge` | Settings | Work on one picture (edges, sky, brush). It makes no sense on another photo. It stays at a film change as today |
| Expired film | Effects · Ageing | The state of the material, not the emulsion. "Charakter: Gealtert" sets exactly this value (`LookCard.kt:17–28`) |
| `trichrome`, `sequence` | Effects · Series, marked as "takes several frames" | They are normal live values. The shutter reads them and takes a burst (`Capture.kt:741–750`, `ViewfinderController.kt:648`). So they already travel in the look, and the concept needs nothing new for them |
| "Lang" (long exposure) | Capture, **not** in the recipe | It is no value of the look but a plan of the camera and a recipe field of the photo. It needs a tripod and the right light, and the simple mode switches it off on purpose (`CaptureMode.kt:27`). A recipe that silently makes the shutter slow is a trap |
| Double exposure | Capture | Needs two actions of the user |
| Film border (docs/31) | Export, as today | It changes the size of the picture and carries film name and number. In the look it would be in every photo until the user develops it again. `lantern_slide` and `carrier_border` are the frames inside the picture and remain effects |

## 3. Behaviour

### 3.1 When the film changes

| Layer | Viewfinder and look card | Darkroom |
|---|---|---|
| Film | new film with its default output | same |
| Settings | as today: start values of the new film | as today: untouched values take the new start value, changed values stay for the same output |
| Effects | **stay, always the exact value** | **stay** |
| Borrowed values of an active recipe | stay | stay |

- Filter, light, output, cross, ageing or a block with the **same film**: effects stay. With the same output all other controls stay too. With a new output only the values of the output are new (brightness, filtration, printer points).
- **Preset bar:** today a tap on a film resets everything. Proposal: effects that the user switched on stay, and the chip of §4.3 shows them. If an own preset was active, its effects leave with it, because they are part of that look. This comes only together with the chip (package 3). Without a visible sign the user would not know why the new film looks strange. Decision 2.
- **Choosing an own preset** replaces film, settings and effects. It is a complete look.
- "Auf den Film zurücksetzen" (`SimpleViewfinder.kt:315`) and "Neu" (`ViewfinderScreen.kt:223`) always clear the effects.

### 3.2 Effects that fit only some films

- **`hand_color` and `metal_toning`** need a black-and-white image. Today only the checkbox is locked (`LookCardUi.kt:266–274`), the shader does not check it. If they stayed at a film change, they would tint a colour film. With the dice this can already happen today, because it keeps the effects and draws any film. Rule: if the new film is a colour film and the output is not black-and-white paper, both are switched off, with the hint "Metalltonung aus: nur mit Schwarzweißfilm". Undo brings them back. If a recipe is active, its value returns with the next black-and-white film, because the recipe knows it.
- **`toning`, `sabattier_paper`** need black-and-white paper. `FilmState.apply` already removes them without paper (`FilmState.kt:68–69`). Because each film change returns to the default output (a scan for black-and-white films), they are lost at nearly every film change. Starter recipes therefore use `metal_toning`.
- All other effects work on every film. A colour film under `cyanotype` is printed in blue, as in reality.
- **`trichrome`, `sequence`:** without further frames a photo stays a still scene (`modules/trichrome/README.md`, `modules/sequence/README.md`). In the darkroom these rows are locked for photos without a series, with the hint "Wirkt nur bei der Aufnahme". Exception: `sequence` kinds 3 and 4 also arrange a single frame.

### 3.3 Recipes, single effects, undo, dice, saving

- **Tap on a recipe:** the effects layer is cleared, then the recipe is laid on. One recipe at a time. Single effects can be added afterwards. The name then shows "· geändert".
- **Tap on the active recipe:** off. Effects go to 0, borrowed values to the film's value.
- **Baking:** a recipe with only live values acts at once. With a filter, ageing or a block the film is baked once, like "Charakter" today.
- **Undo:** unchanged. The snapshot holds look, blocks and all controls (`FilmState.kt:47–51`). It only gets the label as a new field. One tap on a recipe is one step.
- **Dice:** unchanged, it leaves the effects alone. A dice for effects is not planned.
- **Save as preset:** saves the whole look as today. The name suggestion uses the name of the recipe ("Warm 400 · Zeitungsdruck"). The effects alone are saved in the look card, under the active effects ("Als Rezept speichern", §9.4), not in this dialog: one clear place, and it also exists in the darkroom.
- **Intensity:** there is no control for the recipe as a whole. `core.strength` does not serve as one because it fades the film too (§1.4). A common factor on all values is not useful: half a `kind` or half a mask width has no meaning, and 50 % halftone is a double image. Each effect keeps its own strength slider. Left out for good.

### 3.4 Factory presets

- They contain no special effects, so nothing has to be split off.
- Neon keeps its matte, bloom colour and split toning. They are start values of this film and belong to Settings. A user who changes from Neon to another film gets the values of the other film, as today.
- `lateral_ca` and bloom stay start values of the films.
- Own presets with effects stay what they are: complete looks.

## 4. UI

Simple mode first. Pro keeps its tabs and gets the same effects area instead of a second list. Colours, shapes and components stay (`NlgTheme`, `NlgShapes`, `HeaderChip`, tiles as in the film row). Only the dynamic system colours, light and dark from the system; above the viewfinder always dark (docs/34 §7).

### 4.1 Look card

Three sections instead of four: Film, Ton, Effekte. The section "Effekte" of today mixes three layers. Its rows move: Korn, Leuchten (halation) and Schärfe to "Film", Bloom and "Matt" to "Ton", Vignette and ageing to "Effekte".

```
┌─ Effekte ─────────────────────────────────┐
│  Rezepte                         Alle  >  │
│  ┌──────┐ ┌──────┐ ┌──────┐ ┌──────┐      │
│  │ Ohne │ │ Spiel│ │Regen-│ │Zeitung│ ... │   row of tiles, scrolls
│  │      │ │ zeug │ │ dia  │ │      │      │   sideways, like the films
│  └──────┘ └──────┘ └━━━━━━┘ └──────┘      │
│                                           │
│  Aktiv · Verregnete Diaschau · geändert   │
│  Diaprojektion              ──────●──  ×  │
│  Staub                      ───●─────  ×  │
│  Kratzer                    ──●──────  ×  │
│  Ausbleichen                ───●─────  ×  │
│     Mehr  v   (extra controls of a row)   │
│                                           │
│  [ + Effekt hinzufügen ]                  │
└───────────────────────────────────────────┘
```

- Only effects that are **on** have a row. The list is as long as the look is complicated, normally zero to five rows.
- Values that were reachable only in Pro (dust, fading, light leak) appear here as soon as a recipe switches them on.
- "Pro-Werte aktiv" in the header must no longer count values of the effects layer, because the card now shows them (`FactorySimple.kt:57–91`).

### 4.2 Adding an effect

A bottom sheet, the same component as the other sheets. Search plus groups replaces the scrolling.

```
┌─ Effekt hinzufügen ───────────────────────┐
│  [ Suchen: "blau"                      ]  │
│  (Alle) (Optik) (Film) (Druck) (Alter)    │
│  (Präsentation) (Serie)                   │
│                                           │
│  Cyanotypie            Blaudruck       +  │
│  Vignette              dunkle Ecken    ✓  │
│  Bildfolge             mehrere Bilder  +  │
│  Metalltonung   nur mit Schwarzweiß    –  │
└───────────────────────────────────────────┘
```

- One row per effect: name, two or three words on the result, plus or tick. Tapping switches on with the value of `SpecialEffect.on` and the sheet stays open, so several effects can be combined.
- The search also finds the short texts ("blau" finds the cyanotype). These texts are new, about 60 in German and English.
- Effects of the group "Serie" carry the note "mehrere Bilder".
- No preview image per effect. It would mean about 60 renderings. The viewfinder behind the sheet shows the result.

### 4.3 Viewfinder

```
 3:2   HDR   [ Regendia  × ]          header, existing HeaderChip

              (image)

        o        (  O  )        <->    shutter row
   Warm 400   [ Neon 400 ]   Kühl 100  preset bar, films and own looks
```

- The chip appears only while effects are on. It shows the recipe, or "3 Effekte" without a name. It is `active` (`primary`).
- A tap on the chip opens the sheet with the row of recipes and the active effects. The × switches all effects off. A short hint offers Undo.
- Without effects the path is the existing button "Look anpassen". The header stays quiet (docs/34 §7).

**Considered and dropped: a second bar for effects below the films.** It takes height from the image, and film × effect would multiply the looks that the bar bakes in advance (`PresetCarousel.kt:187–190`).

**My presets** gets a second tab "Effekte" with the own recipes (package 4).

## 5. Starter set

All values use existing controls. Borrowed values are in italics. They were checked on 13.12.2026 on reference photos (branch in daylight, evening sky, portrait at a window, church at night, lamp light) with Standard, Warm 400, Neon 400, a slide film and B/W neutral 400. The files are `core/presets/src/main/assets/effects/<id>.json`.

| Recipe | Look | Values | Bakes |
|---|---|---|---|
| Spielzeugkamera (Toy camera, `toy_camera`) | Warm light leak, dark corners, color fringes, slight barrel | `light_leak` variant `rueckwand`, *`lateral_ca.strength` 25*, `distortion.amount` −0.15, `vignette.ev` 1.2, `fringe.strength` 0.6, `fringe.mode` 1, `light_leak.strength_ev` 3.5, `light_leak.attenuation_green` 0.8, `light_leak.attenuation_blue` 0.1, `light_leak.light_cct_k` 3200, `light_leak.size_mm` 3 | yes |
| Amerikanische Nacht (Day for night, `day_for_night`) | Dark blue moonlight; on black-and-white only dark | filter `kalt131`, *`core.brightness_ev` −1.5*, `vignette.ev` 0.5, *`split_tone.shadow_hue` 220*, *`split_tone.shadow` 0.3* | yes |
| Zeitungsdruck (Newsprint, `newsprint`) | Gray halftone dots on yellowish paper | *`core.contrast` 1.4*, `halftone.amount` 1, `halftone.kind` 1 | no |
| Verregnete Diaschau (Rainy-day slide show, `rainy_slides`) | Warm, reddish faded projection with scratches and dust | `aging.fade` 0.35, `dust.amount` 0.7, `dust.scratches` 0.7, `projector.amount` 1, `projector.hotspot` 0.5, `vignette.ev` 0.5 | no |
| Standentwicklung (Stand development, `stand_development`) | Softer contrast, stronger edges, slightly cloudy even areas | *`core.contrast` 0.72*, *`adjacency.strength` 3*, `uneven_dev.mottle` 0.5, `uneven_dev.surge` 0.8, *`core.brightness_ev` 1.1*, `uneven_dev.scale_mm` 12 | no |
| Schmalfilm (Home movie, `home_movie`) | Coarse grain, reddish fading, dark corners, two scratches | *`grain.strength` 2.2*, *`halation.strength` 3*, `vignette.ev` 1.2, `aging.fade` 0.35, `dust.amount` 0.4, `dust.scratches` 0.6, `projector.amount` 0.4 | no |
| Laternenvortrag (Magic lantern show, `magic_lantern`) | Warm picture in the dark paper mask of a glass slide | `dust.amount` 0.15, `lantern_slide.amount` 1, `projector.amount` 0.6, `projector.warmth` 0.5 | no |
| Nasse Platte (Wet plate, `wet_plate`) | Monochrome, red turns dark, wavy black plate edge | `edge_smear.amount` 0.4, `vignette.ev` 0.4, `collodion.amount` 1, `collodion.edge` 0.6, *`core.brightness_ev` 1.2*, `collodion.ortho` 0.35, *`core.contrast` 0.88*, *`split_tone.shadow` 0*, *`split_tone.high` 0*, `collodion.auto_exposure` 0.7 | no |
| Flohmarktfund (Flea market find, `flea_market`) | Instant picture with a pale undeveloped edge, yellowed, one scratch | `aging.fade` 0.2, `aging.yellowing` 0.6, `dust.scratches` 0.5, `instant_chem.amount` 0.6, `instant_chem.cast` 0.15 | no |
| Schülerzeitung (School paper, `school_paper`) | Hard black-and-white photocopy with streaks | `photocopy.amount` 1, `photocopy.contrast` 1.8, `photocopy.streaks` 0.5 | no |
| Dachbodenfilm (Attic film, `attic_film`) | Dull olive veil, flat, coarse grain | ageing `zimmer10`, *`core.contrast` 0.9*, *`grain.strength` 2*, *`matte.amount` 0.8*, `aging.yellowing` 0.3, `crossover.shadow` 0.12 | yes |
| Traumbild (Daydream, `daydream`) | Soft glow, light mist, smeared edges | `diffusion` variant `flou1-2`, `haze.density` 0.05, `edge_smear.amount` 0.6 | yes |
| Kunstmappe (Art portfolio, `art_portfolio`) | Warm brown photogravure with plate mark on laid paper | `gravure.amount` 1, `gravure.plate_mark` 0.7, `paper_texture.amount` 0.4, `paper_texture.kind` 1 | no |
| Fotoautomat (Photo booth, `photo_booth`) | Strip of four black-and-white frames | `sequence.interval_s` 1, `sequence.kind` 4, `sequence.auto_exposure` 1, *`core.brightness_ev` 0.5*, *`highlights.amount` 1* | no |

Changed against the first draft after looking at the images:
- **Light leak of the toy camera:** 7 EV covered half of the photo, on Standard in pure red. Now a narrow edge of 3 mm with 3.5 EV. The layer behind the red one gets more light and the light is warm (3200 K), so the glow is orange on every film and in every scene light.
- **Dust and scratches** were invisible below about 0.4, so the projection recipes got more of both.
- **Attic film:** `dachboden20` put a solid teal or violet veil on the image, depending on the film. Now `zimmer10` with a matte print and yellowing, similar on every film.
- **Wet plate** was too dark, because the collodion sees only blue light. At night it turned almost black, because warm light has nearly no blue. It now also sees some green (`collodion.ortho`) and borrows more brightness with slightly less contrast. The user chose these values (14.12.2026): daylight photos keep the strong blacks of a plate, and a night photo was still about 0.9 EV darker than the film alone. Since 14.12.2026 the plate exposes longer in low light (`collodion.auto_exposure`): night photos are about as bright as the film alone, daylight photos stay the same. 0.7 and not 1, because at 1 they were 0.4 to 1 EV brighter than the film. The split toning of the Neon films is set to 0, so the plate is neutral there too.
- **Photo booth:** its paper curve squares the light, so a night photo sank into the black of the paper. For a short time the recipe had less contrast (0.5) and more brightness (2 EV) against this, but then daylight photos were flat. Since 14.12.2026 the paper exposes longer in low light (`sequence.auto_exposure`). The contrast is back at the hard paper (no key), with 0.5 EV more brightness. Night photos are about as bright as the film alone.
- **Stand development** was hardly visible. Now clearly softer contrast with open shadows and wide, weak clouds (12 mm), which do not look like dirt in the sky. The edge effect was already at the maximum of 3. It needs the full photo: at 36 µm per pixel (viewfinder) it is narrower than half a pixel and switched off.
- **Newsprint** needed more contrast, **school paper** less.

- Twelve to fourteen recipes are enough. More make the row as unclear as the list is today.
- No recipe uses `toning` (§3.2) or the film border.
- "Standentwicklung" and "Schmalfilm" change mainly film factors. They work because recipes may borrow them, and they show why this list of allowed names exists.

## 6. Storage and sharing

### 6.1 Is format 4 needed?

**No.** Format 3 already names the module for each value, keeps unknown names and needs no film-specific meaning for effects.

| File | Change | Format |
|---|---|---|
| Photo recipe | optional label `effects` | `nlg.recipe/3` |
| Own preset | optional label `effects` | `nlg.userpreset/3` |
| Shared look | optional label `effects` | `nlg.preset-share/3` |
| Effect recipe (own file) | new, body as in `LookFile` | `nlg.effects/1` |
| Shared effect recipe | new | `nlg.effects-share/1` |

```json
{"format": "nlg.effects-share/1", "name": "Verregnete Diaschau",
 "settings": {"projector.amount": 1, "projector.hotspot": 0.5, "dust.amount": 0.35,
              "dust.scratches": 0.3, "aging.fade": 0.35},
 "modules": [], "variants": {}}
```

By the same estimate as in §1.4 such a recipe needs about 370 characters in the QR code instead of 2600. It scans easily.

### 6.2 Existing photos and presets

- Nothing is converted. No value gets another name, unit or default. The engine gets the same numbers, so **every photo develops to the same image**.
- The layer is derived when the look is loaded. An old preset with `projector` and `dust` shows two active effects without a recipe name.
- The new behaviour acts only on new user actions (film change), not on loading.

### 6.3 Compatibility

| From → to | Result |
|---|---|
| Old look → new app | complete, effects recognised by name |
| New look → old app | same image. The label is ignored; a recipe keeps it (`Recipe.kt:132`, `179`), an own preset drops it when it is saved again |
| Effect recipe → old app | cannot be used. The old app must say so. Therefore the QR code keeps the prefix `NLGP1:`. With another prefix the old scanner would simply not react (`PresetSharing.kt:228`). With the same prefix the import reads the format, rejects it (`PresetShare.kt:89–90`) and shows "import failed" |
| Old look → new app, only its effects | possible, because the table can take them out ("Nur Effekte speichern") |
| Recipe with a module that the receiver does not know | the known effects act, the unknown names are kept (`LookFile.kt:106`) |

The import of a recipe uses the same checks as a look (`checkLive`, `checkAdjust`, `PresetShare.kt:146–186`), without film, output and light. It accepts only names of the effects layer and the allowed borrowed names.

### 6.4 Smaller QR codes for looks

When sharing, leave out every live value that equals the **general default** (`RecipeSettings.fromNamed(emptyMap())`). Both the old and the new app fill exactly these values when reading, so nothing changes. Two conditions:
- Values that only equal the default of the *film* must be written. The reader does not know them as missing.
- `core.strength` is always written. An empty `settings` means "start values of the film" (`UserPresets.kt:18`, `ViewfinderController.kt:697`).

Own presets and recipes stay complete. There the full list protects against a later change of a default.

## 7. Engine and lab

**Nothing has to change.** The separation lives in Kotlin.

- The engine gets the same flat settings and the same baked blocks. Shader order, parity tests and the pack stay.
- Film start values already come from the pack and contain no effects (§1.1).
- The table module → layer is a Kotlin file, not a field in `module.yaml`. A field would touch 86 files, the schema and the generator for one enum that only the app reads. A test makes sure that no new module is forgotten. If the lab ever needs the layer, the field can follow.
- One thing stays imperfect: `core.strength` also fades effects (§1.4). A correct solution (mix before `print.*`) changes existing photos with a strength below 100 %, so it is **not** proposed.
- The checks of the starter values use the existing contact sheets in the lab. No new lab code.

## 8. Risks

| Risk | Answer |
|---|---|
| The user forgets an active effect after a film change | Chip in the viewfinder; the preset bar keeps effects only from package 3 on |
| A recipe with a filter or block makes the preset bar slow: the pre-baked looks are plain films (`ViewfinderController.kt:769–770`) | `plainLook` gets the filter, ageing and blocks of the active effects |
| A control dragged during baking is lost (only six values are merged, `FilmState.kt:87–91`) | The same hand-over takes the effects from the state at the end of the baking |
| Two strong print processes at once look bad | Allowed. A recipe replaces the old one, so it happens only on purpose |
| A later film gets a start value for an effect control | Test: no name in `defaults` of any `film.json` belongs to the effects layer |

## 9. Work packages

Each package can be shipped alone. Tests run on the JVM or on the emulator.

| # | Package | Content | Files | Tests | Risk | Size |
|---|---|---|---|---|---|---|
| 1 | **Effects stay** | Table module → layer. One pure function that lays the effects of the old state over the new film values and switches off black-and-white effects on a colour film. Used in `FilmState.apply` (not in `choose`/`choosePlain`) and in the darkroom branch for another output. `factoryOnLook` passes the controls on if the output stays | new `EffectLayer.kt` (core/presets), new `EffectValues.kt` (core/lookui), `FilmState.kt`, `PresetFactory.kt`, `DarkroomController.kt` | JVM: each catalog module has exactly one layer; no film start value in the effects layer; hand-over for film, filter, ISO, other output; black-and-white case. Emulator: slide frame survives the filter chip | low | **S** |
| 2 | **Recipes** | `EffectStack` with reader and writer, starter set as assets, row of tiles in the look card, label in look, snapshot and recipe, name suggestion, "Original" respects effects. "Pro-Werte aktiv" does not count the values of the active recipe, otherwise it would appear for dust or fading | new `EffectStack.kt`, assets `effects/*.json` (core/presets), `LookCardUi.kt`, `FilmState.kt`, `FactorySimple.kt`, `PresetFactory.kt`, `Capture.kt`, `DarkroomScreen.kt`, `Recipe.kt`, `UserPresets.kt`, `LookMemory.kt`, `LookValues.kt` | JVM: each starter recipe valid, only allowed names, on and off returns to the film values, label survives a round trip, old files read the same. Emulator: tile in viewfinder and darkroom | medium (borrowed values) | **M** |
| 3 | **Find and combine** | Section "Effekte" with active rows, sheet with search and groups, chip in the viewfinder, effects stay in the preset bar, pre-baking with the blocks of the recipe. Rows move between the sections | `LookCardUi.kt`, `SpecialEffects.kt` (rows for dust, fading, light leak …), new `EffectSheet.kt`, `SimpleViewfinder.kt`, `PresetCarousel.kt`, `ViewfinderController.kt`, strings | JVM: every effect of the layer has a row and a short text; search. Emulator: look card, chip, font scale 2.0, dark mode | medium (much UI, existing UI tests change) | **L** |
| 4 | **Own recipes** | "Nur Effekte speichern", store, tab "Effekte" in My presets with rename and delete | new `EffectStacks.kt` (store like `UserPresets`), `PresetFactory.kt`, `MyPresetsScreen.kt`, `DarkroomScreen.kt` | JVM: store, name clash. Emulator: save, rename, delete | low | **M** |
| 5 | **Share** | Share a recipe as file and QR code, import distinguishes look and recipe, smaller QR codes for looks | new `EffectShare.kt`, `PresetShare.kt`, `PresetSharing.kt`, `MyPresetsScreen.kt` | JVM: round trip, import checks, old reader rejects cleanly, QR code of a full look below the limit, values after the smaller code are identical (`PresetShareTest`, `PresetFormatGoldenTest`) | low | **S** to **M** |

### 9.1 Built: package 1, effects stay (13.12.2026)

- `EffectLayer` (core/presets) holds the table of §2.3. `EffectLayerTest` checks that every module has exactly one layer and that no film start value is an effect.
- `handOverEffects` (core/lookui, `EffectValues.kt`) lays the live effects of the old state, read at the end of the baking, over the new film's values. On a colour image it switches off `metal_toning` and `hand_color`; a snackbar names them (`MonoOffHint`). With the same film and output there is no such check: the user may have set the value on purpose.
- `FilmState.apply` takes what stays: nothing (preset bar until package 3), effects (other film), effects and main values (ISO), everything (same film with another filter, light, output, cross or ageing). With a new output of the same film only brightness, filtration and printer points are new.
- Baked blocks of the effects layer keep their own values at a film change; before only the block itself stayed.
- Dice of the look card: same function, so a colour film no longer keeps `metal_toning` or `hand_color`. Vignette, dust and fading now stay too. The big dice in Pro still starts from a clean film.
- Darkroom: `carryOver` (`FilmDefaults.kt`) does the same there. Another output of the same film keeps all controls except the three values of the output.
- Tests: `EffectLayerTest`, `FactorySimpleTest`, `FilmDefaultsTest`, on the emulator `EffectsStayTest` (film, speed, filter, undo; it failed before the change).

### 9.2 Built: package 2, recipes (13.12.2026)

- `EffectStack` (core/presets) reads and writes `nlg.effects/1` and checks the names against `EffectLayer` and the borrowed list of §2.2. The 14 starter recipes are assets, the app translates their names by the ID.
- `EffectRecipes.kt` (core/lookui) switches recipes on and off as pure functions for viewfinder and darkroom. Off clears the effects layer and returns the borrowed values to the film. Dodging and multiple exposure stay, they are no effects.
- `EffectTiles.kt`: row of tiles at the top of "Effekte" in the look card, in the viewfinder and the darkroom, with "Aktiv · <name> · geändert" above it. "Geändert" counts effects and borrowed values, not the tone. "Ohne" or a tap on the active tile switches off. Filter, ageing or a block bake once, all other recipes act at once.
- The label `effects` is in the snapshot (undo), the remembered look, the photo recipe, own presets and shared looks. It is written only if a recipe is on, so files without one keep their exact text. It is not shown while all effects are switched off by hand.
- A film change, also with the ISO gesture, keeps the recipe and its borrowed values. The preset bar gives the pure film until package 3.
- Saving suggests "Film · recipe" as the name. "Original" in the darkroom now respects effects, front filter and ageing. "Pro-Werte aktiv" does not count what the active recipe set.
- The tabs of Pro have no tiles; the Pro switch is hidden at present.
- Same image as before: `PresetFormatGoldenTest`, `RecipeFormatGoldenTest` and `LookV1GoldenTest` are unchanged and green. A digest over 82 stored photo recipes (text) and 11 rendered looks is identical before and after.
- Tests: `EffectStackTest`, `EffectRecipesTest`, `RecipeEffectsTest`, `LookMemoryTest`, `LookValuesTest`, `FactorySimpleTest`; on the emulator `EffectRecipesTest` (on, changed, replaced, undone, off; photo with a recipe, darkroom, film change there) and `LargeFontDarkTest`.

### 9.3 Built: package 3, find and combine (14.12.2026)

- `SpecialEffects.ALL` (core/lookui) has one row for every effect of the layer that the app can set: 68 rows in the six groups of §4.2. `dust` gives two rows (dust, scratches), `aging` three (fading, yellowing, silver mirroring). Only the L modules of §2.3 have none.
- A row has a strength (live controls) or is a choice of a variant (front filter, expired film, blocks). A choice changes the look and bakes. At most one block of a kind is on, as before: diffusion, glow and veil replace each other, and so do toning, both Sabattier effects and dodging.
- Another variant or switching off also drops the own values of the block, such as the light leak of the toy camera recipe. Off is then exactly the film.
- Every row has a name and a short text in German and English. `matchesSearch` (`EffectSearch.kt`) finds both; "ü", "ue" and "u" are the same.
- **Look card** (`LookCardUi.kt`, `EffectRows.kt`): three sections. "Film" got grain, light sources and sharpness, "Ton" got bloom with its color and "Matt". The tiles "Charakter" are gone: "Matt" is a row with five steps, "Gealtert" is the effect "Abgelaufener Film". The vignette is an effect with a slider from −1 to 2 EV.
- "Effekte" shows the recipes, one row per active effect and "Effekt hinzufügen". A row stays while the user sets its strength to 0. It goes with ×, with another recipe or when the card closes. × does what the checkbox did.
- **Sheet** (`EffectSheet.kt`): search, group chips and all 68 rows. It takes 60 % of the height and does not dim the image. Locked rows show the reason (`SpecialEffect.locked`): black-and-white image, black-and-white paper, or "Wirkt nur bei der Aufnahme" in the darkroom. There `sequence` starts with kind 3 on a photo without a series and offers only 3 and 4.
- The photo has a series if it has further frames and no block for a multiple exposure (`isSeries`, darkroom).
- **Effects act at once** and bake afterwards if a filter, ageing or a block changes (`changeEffects`). Controls moved meanwhile stay.
- "Pro-Werte aktiv" counts no effects any more. "Matt" is a value of the card, whatever its strength.
- **Dice:** it leaves ageing alone now, because that is an effect. Every third roll is still matte.
- **Not built:** the second effects area in Pro (§4). Pro is hidden, its tabs stay as they are.
- Toning and Sabattier on paper stay locked in the simple mode as long as the output is not black-and-white paper, and only Pro can choose the output.
- At a font scale above 1.5 the name of a slider has a line of its own.
- Tests: `EffectRowsTest`, `SpecialEffectsTest`, `LookCardTest`, `FactorySimpleTest`, `DarkroomChangesTest`; on the device `EffectRowsUiTest`, `EffectRecipesTest`, `EffectsStayTest`.
- **Chip** (`EffectChip` in `SimpleViewfinder.kt`): name of the recipe, otherwise "1 Effekt" or "3 Effekte". It stands beside the scrolling row of the header, so it is always in view. A tap opens the look card at "Effekte", × runs `clearEffects` and the snackbar "Effekte aus" offers Undo. The chip also counts the effects of an own preset.
- **Preset bar:** `FilmState.chooseFilm` keeps filter, ageing, blocks and controls of the effects and the recipe with its borrowed values. Dodging, multiple exposure and all other settings go, as before. An own preset takes its effects with it. `choosePlain` still gives the pure film for the first start, "Neu" and "Auf den Film zurücksetzen".
- On the way through a color film a black-and-white effect goes off and does not come back with the next black-and-white film. No starter recipe has one, so the rule of §3.2 about recipes has no case yet.
- **Pre-baking:** the bar bakes `FilmState.barLook` in advance, and `chooseFilm` takes its values from the same function, so both ask for the same look. The number of looks baked in advance did not change.
- **Controls moved during the baking** (§8): `FilmState` notes them by name and puts them on top when the film is ready. This holds for a film change, a restored look and an own preset. Before, six fixed values were taken over, also those that nobody had moved.
- Tests: `BarEffectsTest`; on the device `EffectChipTest` and `PresetCarouselTest.neighborsArePrebakedWithTheEffects`.

### 9.4 Built: package 4, own recipes (14.12.2026)

- **Store:** `EffectStacks` (core/presets) keeps own recipes in `filesDir/effects/<id>.json`, format `nlg.effects/1` with an optional `createdAt`. Writing is shared with `UserPresets` (`writeSynced`: temp file, fsync, rename). Own IDs start with `e-`, so they never collide with a starter. A broken file, or one whose content has another ID than its name, is skipped. Like own presets they are not in the Android backup.
- `FilmLibrary.effectStacks` gives the own recipes (newest first), then the starters. The tiles show "Ohne", own recipes, starters. Every own recipe has the same drawn tile: three sliders in the system colors.
- **Place:** "Als Rezept speichern" stands in the section "Effekte" of the look card, below "Effekt hinzufügen", in the viewfinder and the darkroom. It is there only while effects are on.
- **Content** (`savedEffects` in `EffectRecipes.kt`): every live control of the effects layer that differs from its module default, front filter, ageing, and blocks of the layer with their values. Of the borrowed controls it stores only those that the active recipe had set, with their current values. A `core.contrast` that the user moved without a recipe belongs to the look and is not saved.
- **Name:** the suggestion is the name of the recipe, or of the effect if only one is on. The app cleans the name and makes it unique among the own recipes and the translated starters. After saving, the new recipe is the active one.
- **Overwrite:** only if an own recipe is active and changed. ID, name and place in the list stay. Starters cannot be overwritten.
- **My presets:** tabs "Looks" and "Effekte". A row shows name and effects, its menu has rename and delete (with undo, 5 s). There is no edit button: switch the recipe on, change it and overwrite it.
- **Looks and photos never change** when a recipe is renamed, overwritten or deleted. The app shows the current name while the recipe exists, otherwise the name in the label. Without the recipe nothing is "geändert", "Ohne" and × still work, and what it borrowed does not count as Pro values.
- Tests: `EffectStacksTest`, `EffectRecipesTest` (save, off, on again gives the same look); on the device `OwnRecipesTest`.

### 9.5 Built: package 5, share (14.12.2026)

- **Recipe as a file or QR code:** `EffectShare` (core/presets) writes `nlg.effects-share/1`: name and values, no ID and no creation time. The menu in the tab "Effekte" has "Als Datei teilen" (`<name>.nlgeffects.json`, FileProvider) and "QR-Code zeigen". The QR code has the prefix `NLGP1:` like a look.
- **One import for both kinds:** `Shared.read` looks at `format` and gives a look or a recipe, from a file and from a QR code. A recipe becomes an own recipe with a new ID and a unique name. The screen changes to the tab of the kind, and the message names it.
- **Checks:** size, depth, number and value checks are those of a look (`parseJson`, `checkLive`, `checkAdjust`). Filter and ageing must exist, there must be at least one value, and the name is cleaned. Only names of the effects layer and the borrowed ones of §2.2 are allowed. Other known names are an error, also those that `LookFile` only sets aside, and so are film, output and light. Unknown names are kept. The same rule holds for stored recipes (`EffectStack.read`).
- **Older apps** reject a recipe with their normal message. `EffectShareTest.theLookReaderRejectsARecipe` ran against the look reader of 8ad93fc before it was changed.
- **Smaller QR codes for looks** (§6.4): `PresetShare.toQr` leaves out the controls at their general default and always writes `core.strength`. `unpackQr` fills them in again, so an imported preset keeps the full list. An older app fills in the same values. Only the QR code is smaller, the shared file and own presets are complete.
- **A list without `core.strength` is written as it is.** The app itself always writes this control, only partial lists from tests and old files lack it. An empty list stays empty (start values of the film).
- **Sizes** (characters in the QR code, 61 films × 4 recipes × 2, limit 3391): a look 2955 to 3084 before, 260 to 666 now. The 14 starter recipes need 203 to 387.
- Tests: `EffectShareTest`, `PresetShareTest` (every film, with and without effects, new and older reader); `PresetFormatGoldenTest` is unchanged; on the device `OwnRecipesTest.sharedAndImported` (file, QR code read from the screen, import of both kinds and of a broken file). The scan with the camera is not tested.

**The leanest version**
- **Package 1 alone gives the most benefit per effort.** It makes "any effect with any film" true, corrects the filter bug and the inconsistent cases of §1.3, and changes no screen and no file.
- Packages 1 and 2 together are already a good stopping point: recipes exist, and the effects that only Pro shows become usable.
- Package 3 is the answer to the 48 checkboxes. Packages 4 and 5 only make sense if recipes are used.

**Left out for good:** format 4 and migration, a separate effect object inside the look, a strength for the whole recipe, two recipes at once, film border in the look, "Lang" in recipes, a second bar, preview images per effect, a dice for effects.

## 10. Decisions for the user

| # | Question | Recommendation | If yes | If no |
|---|---|---|---|---|
| 1 | Separate only in the app and keep the file format? | **Yes** | Nothing is converted, old photos and old app versions stay safe, the first package is small | Film and effects are separate objects in the file. This needs format 4 and a conversion of all presets and photos. The app looks the same to the user |
| 2 | Should effects stay on when you tap another film in the bar below the image? | **Yes**, from package 3 on, with a visible chip | You try one effect with many films by swiping. You must switch the effect off yourself (one tap) | A tap on a film always gives the pure film. To combine, you go through "Look anpassen" each time |
| 3 | Does a recipe replace the effects that are already on? | **Yes** | Always one clear look; add single effects afterwards | Recipes add up. More freedom, but soon nobody knows what is on, and strong processes lie on top of each other |
| 4 | Effects as a section with search plus chip, instead of a second bar in the viewfinder? | **Section, search and chip** | The image stays large, the long list disappears | A bar is faster to reach but takes height from the image and makes swiping slower |
| 5 | Film border and long exposure stay outside the recipes? | **Yes** | A border can still be chosen when sharing, the original stays without it; no recipe makes the shutter slow | A recipe can do more, but each photo then carries the border until you develop it again, and a long exposure blurs without a tripod |
| 6 | How far should we build? | **Packages 1 and 2 first, then look at it on the phone, then 3** | Early benefit, and the large UI package rests on experience | All five at once: much more work before you can judge whether you use recipes at all |
