# 34 – Simple Mode and Pro Mode

Plan of 8.11.2026, at the user's request: the app gets two modes.
- **Einfach (Simple):** fewer controls, but all settings needed for presets.
- **Pro:** the app as it is today.

The plan defines settings, design, interface, operation and the switch. The user's decisions of 8.11.2026 are incorporated (§10).

**Basis:**
- docs/14 (simple view of the viewfinder), docs/15 (Presets Factory), docs/17 (carousel)
- docs/21 §4 (Simple Mode of the Factory), docs/22 §5 (quick access applies until leaving), docs/23 (film roll)
- docs/27 (strength), docs/28 (UX inventory)
- Skills `mobile-app-ui-design` and `claude-android-ninja`

**Starting point:** Since `8ea1ae2` no separate "full view" exists. Today's Pro scope sits in three places:
- in the viewfinder chips: HDR, Lang (long), Bokeh. The chip "Messung" (metering) was removed on 24.11.2026 (docs/30). 2× and Rolle (roll) are in the viewfinder menu since 10.11.2026. In the header they show only while they are running.
- in the Factory under "Alle Einstellungen" (all settings).
- in the darkroom under "Alle Einstellungen".

**Replaced:**
- docs/21 §4: The switch "Alle Einstellungen ▸" / "‹ Einfach" in the Factory is replaced by the mode.
- docs/28 §5: The same applies to the simple mode of the darkroom.

## 1. Principles

1. **The mode changes only the interface, never data.**
   - Photos, presets and recipes stay the same.
   - Camera and film preview keep running when switching: the same surface, no reopening, no rebaking.
2. **Pro is the app of today.** Nothing is dropped in Pro. The only change: Factory and darkroom open directly there with all settings (§4.2).
3. **Simple shows everything a preset needs.** This includes film, speed, strength, development, brightness, contrast, highlights, shadows, warmth, toning, grain, light sources, bloom, vignette, sharpness and character (§4.1, 18 rows). A preset can thus be created, edited and saved completely.
4. **What Simple does not show keeps working, with one exception:**
   - **Look values from Pro** (output, cross, scene light, filter, push, blocks, groups from other films) stay active in the preset. The label "+ Anpassungen" (adjustments) indicates this (§3.2).
   - **Capture techniques** run in Simple on automatic or off. HDR is automatic or off (choice in the viewfinder). A series or sequence from Pro counts as automatic. Long exposure is off. Double exposure is off. The roll is paused. The Pro values stay stored and apply again as soon as Pro is on. Otherwise an invisible switch would change photos.
   - **File settings** (file format, compression, photo size, color space, live preview) apply in both modes. They do not change the image in surprising ways.

## 2. The switch

### 2.1 Where

- **Menu sheet, at the very top:** M3 segmented switch "Einfach | Pro" (`SingleChoiceSegmentedButtonRow`), below it a sentence about the chosen mode (§9).
- **Settings, first row:** the same switch in the group "Modus" (mode).
- **From within the work:**
  - **Look card** in Factory and darkroom: The last row switches Pro on. Its text is "Ausgabe, Licht, Filter und weitere Effekte gibt es im Pro-Modus ›" (output, light, filters and more effects are in Pro mode). Afterwards the same screen shows all settings.
  - **Sheet behind "+ Anpassungen":** The button "Im Pro-Modus öffnen" (open in Pro mode) switches Pro on and opens the Factory with this look.

### 2.2 Default

- **New installation:** Simple, without an introductory question.
- **Update:** If a settings file already exists (`files/settings/app.json`), Pro applies. For existing installations nothing changes.

### 2.3 When switching

- **Simple → Pro:**
  - The Pro chips fade in within ≈ 200 ms, slightly staggered. The color temperature is in both modes and stays.
  - The phone gives a haptic tick (`CONFIRM`).
  - A note appears at the bottom: "Pro-Modus an" (Pro mode on) with "Rückgängig" (undo).
- **Pro → Simple:** The note reads "Einfacher Modus an" (simple mode on) with "Rückgängig". In addition there are special cases:
  - **Double exposure running:** The app first asks "Doppelbelichtung verwerfen?" (discard double exposure?). On "Abbrechen" (cancel), Pro stays.
  - **Roll loaded:** The roll pauses. Photos from Simple do not land on the roll, and its counter stands still. In Pro the roll continues. The note says so (§9).
  - **Long selected:** Long is off in Simple. The note says so.
- **No "PRO" badge in the viewfinder.** You can see the mode from the chips. The menu shows it at the top.

## 3. Viewfinder

### 3.1 Simple and Pro

| Area | Simple | Pro in addition (as today) |
|---|---|---|
| Header | Format, "AF/AE gesperrt" (locked), HDR Auto/off (tapping toggles), "+ Anpassungen" | HDR with all modes, Lang, Bokeh (chip: off, Klar, Seifenblase, Weich, f/1.4 to f/4). 2× and Rolle show only while they are running (counter, cancel) |
| Format | 3:2, 4:3, 1:1, 16:9 | plus 5:4, 7:6, 65:24 |
| In the image | Brightness and shadows (right), color temperature (left, ±150 mired, not for B&W paper), zoom, focus and lock | same |
| Shutter row | last photo, shutter button, switch camera | film canister instead of thumbnail when a roll is loaded |
| Bar | Carousel with strength, long press → Factory, "+ Neu" (new) | Roll and double-exposure bar |
| Footer | Menu, adjust look (slider button, TalkBack "Look anpassen") | same |
| Menu | Switch Einfach \| Pro, settings, gallery, presets, about | plus the rows "Doppelbelichtung" and "Rolle" with current value (since 10.11.2026, instead of fixed chips) |

- **Format in Simple:**
  - If a Pro format is selected (e.g. 65:24), the chip continues to show it. It also continues to apply.
  - The next tap jumps to 3:2 and afterwards cycles only through the four formats.
- **For both modes:**
  - The gear at the bottom left opens the menu and yet is called "Einstellungen" (settings) (docs/28 §2.1). It becomes a menu icon with the label "Menü".
  - The zoom steps get at least 48 dp (today 40–43 dp).

### 3.2 "+ Anpassungen"

- **When it appears:** The label sits at the top right as soon as the look has values that Simple does not show. `hiddenInSimple` does the check, adapted to the new look card. Shadows then no longer count.
- **In Simple a tap opens a sheet:**
  - Title "Dieser Look nutzt Pro-Einstellungen." (this look uses Pro settings), below it "Sie wirken weiter, auch im einfachen Modus." (they still apply, also in simple mode)
  - a list of the affected values, e.g. "Ausgabe: Baryt warm", "Vorsatzfilter: Rot".
  - the buttons "Im Pro-Modus öffnen" and "Auf den Film zurücksetzen" (reset to film).
- **In Pro** a tap opens the Factory as today.

## 4. Adjust look (Factory) and darkroom

### 4.1 Simple: the look card

- **One shared component:** Factory and darkroom share `LookCard`. Today there are two implementations (`FactorySimple.SimpleRow`, `DarkroomSimple.row`) with different rows and styles.
- **Reference:** "0" or "Normal" is always the value of the film.
- **Values from Pro:** If a value lies between two steps, the row shows the nearest step (`SimpleSteps.nearest`). The row changes only when you tap a step.
- **Layout:** M3 list instead of a box. The label is on the left, the value on the right with ▾. A tap opens the steps as chips below it. Only one row is open at a time. The rows are at least 48 dp high.
- **Sections Film · Ton (tone) · Effekte (effects):** They are named like the tabs in Pro.
- **18 rows:** The card has 18 rows. For film families with several speeds, "Empfindlichkeit" (speed) is added as the 19th. Three rows are conditional: "Wärme" (warmth) (not for B&W paper), "Balance Schatten/Lichter" (only if a toning is selected) and "Bloom-Farbe" (only if bloom is above 0). The unit test checks 18 rows for a single film as a print.

| Section | Row | Steps | Visible | Sets |
|---|---|---|---|---|
| Film | Film | one per simulation (13), order like the carousel | always | Film with standard output (`switchFilm`) |
| | Empfindlichkeit (speed) | e.g. 160 · 400 · 800 | only for families (then 19th row) | Member of the family |
| | Stärke (strength) | 25 · 50 · 75 · 100 · 150 · 200 % | always | `strength` |
| | Entwicklung (development) | −2 … +2 steps (push/pull) | always | `push` |
| Ton | Helligkeit (brightness) | −2 … +2 EV in thirds (−2 · −1⅔ · … · 0 · … · +1⅔ · +2) | always | `ev` |
| | Vorbelichtung (pre-exposure) | slider 0 … 100 %; while above 0 a second slider "Belichtung" −6 … 0 EV | always (not counted in the 18 rows) | `preflash.amount`, `preflash.ev` (docs/50 F2) |
| | Kontrast (contrast) | −2 … +2 (factor 0.7 · 0.85 · 1 · 1.2 · 1.4) | always | `contrast` |
| | Lichter (highlights) | −5 … +5 (0.6 each, ±5 = engine limit ±3; shoulder toward the film: − more detail, + earlier into white) | always | `highlights` |
| | Schatten (shadows) | −5 … +5 (0.5 each, −2.5 … +2.5) | always | `shadows` |
| | Wärme (warmth) | −5 … +5 (20 mired each, ±100 mired), at the ends "kühler" (cooler) and "wärmer" (warmer) | not for B&W paper | Lab filtration or printing light (`withWarmth`). For slide film, color filter in the light of light table or projector |
| | Tonung Schatten (toning shadows) | Aus · Blau · Cyan · Grün · Gold · Orange · Rot · Magenta | always | `splitShadow`, `splitShadowHue` |
| | Tonung Lichter (toning highlights) | like Tonung Schatten | always | `splitHigh`, `splitHighHue` |
| | Balance Schatten/Lichter | −2.5 … +2.5 (share of the shadows 100 … 0 %) | only if a toning is selected | `splitBalance` |
| Effekte | Korn (grain) | Aus · Wenig · Normal · Mehr · Stark (0 · 0.5 · 1 · 1.5 · 2) | always | `grain` |
| | Leuchten (light sources) | Aus · Wenig · Normal · Mehr · Stark (0 · 0.5 · 1 · 2 · 3) | always | `halation` |
| | Bloom | 0 · 5 · 10 · 15 · 25 · 50 · 75 · 100 % | always | `bloom` |
| | Bloom-Farbe (bloom color) | Natürlich · Weiß · seven colors | only if bloom is above 0 | `bloomTint`, `bloomTintHue`, `bloomNeutral` |
| | Vignette | Hell · Aus · Leicht · Mittel · Stark (−0.5 · 0 · 0.5 · 1 · 1.5 EV in the corner of the image, i.e. of the format after zoom) | always | `vignetteEv` |
| | Schärfe (sharpness) | Aus · Wenig · Normal · Mehr · Stark (factor 0 · 0.5 · 1 · 1.5 · 2 on the adjacency effects of the film) | always | `adjacency` |
| | Charakter (character) | Frisch · Gealtert · Matt | always | Aging (Gealtert) or raised black (Matt, `matte`) (`Character`) |
| Spezialeffekte (special effects) | 48 checkboxes under four sub-headings (full list in docs/48 §3): **Optik** Dunst, Bodennebel, Lichtstrahlen, Prismenfilter, Vaselinerand, Blendenflecke, Anamorph-Streifen, Verzeichnung, Koma, Verwackeln, Zoomeffekt, Bildfolge; **Film** Kollodium, Daguerreotypie, Infrarot, Redscale, Solarisation, Autochrom, Zweifarbenfilm, Dreifarbenauszug, Runzelkorn, Ungleich entwickelt; **Abzug & Druck** Lith-Abzug, Metalltonung, Tontrennung, Bas-Relief, Tonlinie, Mordançage, Edeldruck, Anthotypie, Gummidruck, Heliogravüre, Farbstoff-Umdruck, Farblichtdruck, Cyanotypie, Opalotypie, Handkoloriert, Strukturraster, Rasterdruck, Siebdruck, Fotokopie, Spiritusumdruck, Sofortbild-Chemie, Sofortbild-Transfer, Gefeilter Negativhalter; **Präsentation** Laternbild, Scanner, Diaprojektion | off · on; when on, a strength slider (main control of the module) and up to three extra controls of the module below the checkbox | always; Metalltonung and Handkoloriert can be switched on only with a black-and-white film or black-and-white paper; Dreifarbenauszug makes the shutter take three frames (docs/50 C1) | the controls of the module (`SpecialEffects.ALL`, test tags `special_<id>`, `special_<id>_amount`, `special_<module>_<control>`, sub-headings `special_group_<group>`) |

- **Section "Spezialeffekte" (since 8.12.2026):** One checkbox per effect module (docs/47, docs/48, docs/50). Switching on sets the module's values from `SpecialEffects.ALL`, switching off sets them to 0. Only while the checkbox is on, a strength slider for the main control of the module appears below it, followed by up to three extra controls of the module (since 12.12.2026, e.g. "Mitte schützen" and "Kamerafahrt" for the zoom effect, "Verfahren" for Edeldruck; list in docs/48 §3). Range, label and default of these sliders come from the generated catalog; a "Verfahren" (process) slider shows the name of the process. The other controls of the module stay as they are and are reachable in Pro.
- **Sub-headings (since 12.12.2026):** The rows stand under "Optik", "Film", "Abzug & Druck" and "Präsentation" (docs/50 §4), an interim structure until docs/51.
- **Vorbelichtung (since 12.12.2026):** In the section "Ton", below "Helligkeit", a slider for the pre-exposure (`preflash`, docs/50 F2). It belongs to the card values like the special effects (`SpecialEffects.PREFLASH`): the dice leaves it, and "geändert" of the section "Ton" counts it. The values belong to the preset like the other card values, the dice leaves them unchanged, and the section shows "geändert" (changed) when a value differs from the film. The rows are not part of the 18 rows above.
- **Effects stay (since 13.12.2026, docs/51 §3.1):** Another film, speed or dice throw keeps the special effects, the vignette, dust and fading. On a color film "Metalltonung" and "Handkoloriert" go off, a snackbar says so. A tap in the preset bar still gives the pure film.
- **Recipes (since 13.12.2026, docs/51 §5):** At the top of "Effekte" a row of tiles with 14 effect recipes ("Spielzeugkamera", "Zeitungsdruck" …) and "Ohne" (none). A tap replaces all effects, a second tap switches off. The line above shows "Aktiv · <name>" and "geändert" after a change by hand. The row is not part of the 18 rows above. The values of the active recipe do not count as Pro values.
- **All sections start expanded** (since 8.12.2026). Before, only "Film" was open at the start. A tap on the section header still collapses it.
- **New compared with today:**
  - **Since 21.11.2026 the card has 18 rows instead of ten.** New compared with the first plan are development, highlights, toning shadows, toning highlights, balance shadows/highlights, bloom, bloom color, vignette and sharpness. The row count of the card is not shortened (§10).
  - **Shadows** is new in the card. In the viewfinder, shadows is a quick correction that is reset on leaving (docs/22 §5). In the card the value belongs to the preset. Raised shadows are a typical film look.
  - **Warmth** is under "Ton" instead of "Film", **character** under "Effekte" instead of "Ton".
  - **The character "Lichtleck"** (plan of 8.11.2026) has that name because the previous name was a brand name. The project avoids brands (docs/06, docs/24 §2). State of 21.11.2026: the steps are named **Frisch · Gealtert · Matt** (`Character.FRESH`, `AGED`, `MATTE`). "Lichtleck" no longer exists in the card.
- **The darkroom gets the same rows.** At the time of the plan it had only film, strength, exposure, contrast and grain.
  - All other rows of the card are added: speed, development, highlights, shadows, warmth, toning, light sources, bloom, vignette, sharpness and character.
  - The film choice shows one simulation per family instead of all 19 films alphabetically (docs/28 Ü4).
  - "Belichtung" (exposure) is called "Helligkeit" here as everywhere.
  - **Why:** Warmth is needed most in the darkroom, because compensating a color cast afterwards is real lab work. The app recalculates light sources and character from the DNG. The DNG stays. "Als Preset speichern" (save as preset) delivers the same values as the Factory.
- **Factory (Simple):**
  - Header as today: cancel, title, dice, save.
  - Above the image: Fill/Whole image, "Vorher" (before) (hold pressed, same wording as in the darkroom), undo.
  - In Simple, the **dice** sets only the values of the card and leaves Pro values and effects unchanged.
  - The save dialog stays as today (docs/15 §3.3).
- **Darkroom (Simple):** "Vorher" hold pressed, "Entwickeln" (develop) in the header, "Als Preset speichern". The status shows only "Original" or "Angepasst" (adjusted) and the preset, without light in K and without "Schätzung" (estimate).
- **End of the card:** "Ausgabe, Licht, Filter und weitere Effekte gibt es im Pro-Modus ›" (§2.1).

### 4.2 Pro

- Factory and darkroom open directly with all settings.
  - **Factory:** the tabs Film, Entwicklung (development), Licht (light), Effekte, Feinschliff (fine-tuning), Bausteine (blocks).
    - New modules with `ui: standard` get a standard card from their `module.yaml` in the tab "Bausteine" (not selectable) or "Effekte" (selectable) (docs/46 §3.4). They exist only in Pro. As long as Pro is switched off in the build (`UiMode.SWITCH_VISIBLE = false`), no user sees them.
    - The hand-written card of `aging` in "Bausteine" (section "Labor") has a slider "Silberspiegel" (`aging.silvering`, docs/50 F4) since 12.12.2026.
  - **Darkroom:** Look, comparison, expert mode, multiple exposure, controls and schema.
- The tab "‹ Einfach" and the switch "Alle Einstellungen ▸" no longer exist. The mode is the only switch.
- The remembered choice `nlg_ui/factory_simple` is dropped (`FactoryModePref.simple`). `factory_image_full` stays.

## 5. Gallery, photo view, menu, My presets

| Screen | Simple | Pro in addition (as today) |
|---|---|---|
| Gallery | Grid, "wird entwickelt …" (being developed), empty state with button "Zum Sucher" (to the viewfinder), long press selects → delete (addendum 8.11.2026) | Row "Rollen" (rolls), contact sheet from the selection |
| Photo view | Share, edit, info, delete. "Mehr" (more) → Share with film border | "Mehr" → Use as first exposure, DNG, TIFF 16 bit |
| Info sheet | Film and preset, strength, captured, size | Light, cross, estimate, all values, copy JSON |
| Menu | Switch, gallery, my presets, settings, About NLG | same |
| My presets | same in both modes | – |

Photos of a developed roll appear in the grid in both modes. Only the row "Rollen" with the contact sheet exists in Pro alone.

## 6. Settings

| Group | Simple | Pro only |
|---|---|---|
| Modus | Einfach / Pro | – |
| Fotos (today "Speichern") | Aspect ratio (4 formats), store location, HDR (auto or off) | File format, compression, photo size, all HDR modes, all 7 formats |
| Bild & Farbe (image and color) | – | Color space |
| Kameraansicht (camera view) | Grid, virtual horizon, viewfinder without film (addendum 8.11.2026), HQ preview in the viewfinder (addendum 22.11.2026) | Diagonals, live preview of the film, autofocus |
| Datenschutz (privacy) | Remove location when sharing, privacy policy | – |
| Für Entwickler (for developers) | – | Camera report, collect crash reports on the device, stored crash reports |
| Info | Version, About NLG | – |

- **Simple** has 11 entries (with mode, HDR, "Sucher ohne Film", "HQ-Vorschau im Sucher" and "Über NLG") instead of 20 and no search.
- **"Absturzberichte sammeln"** (collect crash reports) moves from "Datenschutz" to "Für Entwickler" (docs/28 §3.5).
- **Presentation** (docs/28 §3.6):
  - Title and value are on one line.
  - On/off is a switch, a choice opens a dialog.
  - Detailed explanations are behind ⓘ.

## 7. Design

The rules from docs/28 and the project rule Material You remain:
- System colors, light/dark from the system.
- Selected items in `primary` with `onPrimary`.
- The viewfinder is always dark (`ViewfinderTheme`).
- **everything that appears above the viewfinder is likewise always dark** (since 21.11.2026): the dark variant of the dynamic system colors, no fixed scheme. This applies to the dropdowns of the header (metering mode, HDR) and the menu sheet. It applies also to "+ Anpassungen", the bokeh selection and "Rolle einlegen" (load roll) with its menus. It applies also to the dialogs for long exposure and double exposure. The confirmation dialogs in the viewfinder are dark too (also "Doppelbelichtung verwerfen?" on a mode switch). Scrim and drag handle are dark. The icons of the status and navigation bar behind the sheet are light on dark. **Why:** Previously, menus and sheets followed the system. In a light system they appeared light above the dark viewfinder, precisely while you judge the image. One place implements this: `ViewfinderSurfaceTheme` in `SystemSurfaces.kt`.
- **Full-screen pages that replace the viewfinder continue to follow the system:** settings, gallery, darkroom, "Look anpassen" (Factory), My presets, About NLG.

In addition from the skills:

- **Order of priority:** In the viewfinder, the image comes first, then the shutter button. Everything else stays quiet (semi-transparent, small). In Simple, the entire operation sits in the lower third (thumb zone). At the top there are only the format and notes.
- **Typography:** at most four sizes per screen (22, 16, 14, 12 sp) and two weights (Regular, Medium). Values are not smaller than their label.
- **Spacing:** 8 dp grid. Side margin 16 dp, within a group 8–12 dp, between groups 24 dp. List rows 56 dp, touch targets at least 48 × 48 dp.
- **Icons:** Material Symbols as drawables (`painterResource`), not `Icons.*`.
- **Motion:** Fade in and out in 200 ms with M3 standard easing. The preset switch cross-fades in 150 ms as before.
- **Peak and end:**
  - On release, the ring around the shutter button fills.
  - When the photo is fully developed, the thumbnail briefly pops (scale 1 → 1.08 → 1, 250 ms), with a light haptic tick.
  - The empty gallery invites with a button to take photos.
- **Language:** In Simple there are no technical terms and no units such as K, mired, EV or factor. The color temperature shows "kühler", "neutral" or "wärmer" instead of kelvin, the brightness shows the value without "EV" ("+0,7"). Pro keeps the technical values ("5500 K", "+0,7 EV").
- **Accessibility:**
  - The switch reports its state ("Modus, Einfach, ausgewählt").
  - The vertical sliders announce their value ("Helligkeit, plus 1").
  - Every row of the look card states label and value.
  - Testing is done with font scale 2.0 and in dark mode.

## 8. Implementation

- **Setting:**
  - `AppSettings.uiMode: UiMode` (`SIMPLE`, `PRO`) in the existing DataStore.
  - If the key is missing in an existing file, `PRO` applies. Without a file, `SIMPLE` applies (§2.2).
- **Propagation:**
  - `core/design` depends on no other module and is used by all features. Placed there:
    - `LocalProMode` (`staticCompositionLocalOf { false }`).
    - `@Composable fun ProOnly(content)`.
  - `MainActivity` reads `uiMode` with `collectAsStateWithLifecycle()` and provides `LocalProMode`.
  - Screens get the mode as a parameter. `ProOnly` serves only for small parts.
- **Capture values:**
  - A pure function `effectiveCapture(settings, mode)` implements §1 point 4: HDR, long, double exposure and roll.
  - It sits in the `ViewfinderController`, not in the interface. This way a hidden chip cannot pass a value through.
- **Pausing the roll:** The loaded roll stays in memory but accepts no captures as long as `uiMode == SIMPLE`.
- **Settings catalog:** `SettingDef.level` (`SIMPLE`, `PRO`, `DEVELOPER`). `SettingsScreen` filters by it.
- **Look card:**
  - `LookCard` lives in `feature/darkroom`. `FilmPicker` and `SchemaControls` are already there, and `feature/viewfinder` already depends on it.
  - The rows get values and callbacks. The logic for warmth, character and steps (`SimpleSteps`, `Character`, `withWarmth`) moves along.
- **Texts:** all as string resources, German and English (§9). The test `HardcodedStringsTest` continues to apply.
- **Cleanup** (after approval by the user, not part of the steps):
  - unused strings of the old full view.
  - `drawReport` in `ViewfinderMenu.kt`.
  - `AppSettings.quickAccess` (is read nowhere).

## 9. Texts

| Place | German | English |
|---|---|---|
| Under "Einfach" | Film wählen, Look anpassen, fotografieren. | Pick a film, adjust the look, shoot. |
| Under "Pro" | Alle Regler: HDR, Langzeit, Doppelbelichtung, Rolle und alle Look-Einstellungen. | Every control: HDR, long exposure, double exposure, film rolls and every look setting. |
| Note after the switch | Pro-Modus an · Rückgängig | Pro mode on · Undo |
| | Einfacher Modus an · Rückgängig | Simple mode on · Undo |
| … with a roll loaded | Einfacher Modus an. Die Rolle ist pausiert und geht im Pro-Modus weiter. | Simple mode on. Your roll is paused and continues in Pro mode. |
| … with Lang | Einfacher Modus an. Langzeitbelichtung ist aus. | Simple mode on. Long exposure is off. |
| Question when a double exposure is running | **Doppelbelichtung verwerfen?** Im einfachen Modus gibt es keine Doppelbelichtung. Die erste Belichtung geht verloren. · Verwerfen · Abbrechen | **Discard double exposure?** Simple mode has no double exposure. The first exposure will be lost. · Discard · Cancel |
| End of the look card | Ausgabe, Licht, Filter und weitere Effekte gibt es im Pro-Modus › | Output, light, filters and more effects are in Pro mode › |
| Sheet "+ Anpassungen" | **Dieser Look nutzt Pro-Einstellungen.** Sie wirken weiter, auch im einfachen Modus. · Im Pro-Modus öffnen · Auf den Film zurücksetzen | **This look uses Pro settings.** They still apply in Simple mode. · Open in Pro mode · Reset to film |
| Character | Frisch · Gealtert · Matt | Fresh · Aged · Matte |
| Warmth, ends | kühler · wärmer | cooler · warmer |
| Warmth, shown value (Simple only. Pro shows "5500 K") | kühler · neutral · wärmer | cooler · neutral · warmer |
| Menu button | Menü | Menu |
| TalkBack, switch | Modus, Einfach, ausgewählt | Mode, Simple, selected |

## 10. Decisions (user, 8.11. and 21.11.2026)

| Question | Decision |
|---|---|
| Roll in Simple | only in Pro. A loaded roll pauses in Simple |
| Mode at start | Pro after an update, Simple on a new installation |
| Formats in Simple | 3:2, 4:3, 1:1, 16:9 |
| Sliders in the viewfinder (Simple) | Brightness and shadows |
| Output (scan/print) in Simple | not for now, reassess later |
| Factory and darkroom in Pro | directly with all settings, without the tab "‹ Einfach" |
| Shadows in the look card | yes, tenth row under "Ton" (meanwhile 18 rows, see below) |
| Name of the character with light leak | "Lichtleck" (the previous name was a brand). State of 21.11.2026: steps "Frisch · Gealtert · Matt" |
| Texts of the switch | as §9 |
| HDR in Simple (addendum 8.11.2026) | Auto or off, in the viewfinder by tap and in the settings |

Decisions of 21.11.2026:

| Question | Decision |
|---|---|
| Look card in simple mode | stays at 18 rows (not shortened to ten) as long as Pro mode is hidden. The documentation follows the actual state (§4.1) |
| Viewfinder sliders in simple mode | Shadows and color temperature stay in simple mode |
| Surfaces above the viewfinder | always dark (dark variant of the system colors), because light menus and sheets above the dark viewfinder disturb the judgment of the image. Full-screen pages continue to follow the system (§7) |
| Color temperature in the viewfinder (Simple) | "kühler", "neutral" or "wärmer" instead of a kelvin number. Pro shows "5500 K". |

## 11. Tests

- **JVM:**
  - `SettingsCatalogTest`: Every setting has a level. The Simple list is exactly the one from §6.
  - `AppSettingsTest`: `uiMode` is `SIMPLE` without a file and `PRO` for an old file without the key.
  - `effectiveCapture`: In Simple, HDR automatic, long off, double exposure off and roll paused apply. In Pro the stored values apply.
  - `LookCard` logic: steps, nearest step, warmth (not for B&W paper), character "Frisch · Gealtert · Matt".
- **Device** (via `am instrument`, only the affected tests): new `UiModeTest` with four cases.
  - Simple shows no chips for HDR, long, 2× and roll and no "Alle Einstellungen". The color temperature is also there. The format chip cycles only through the four formats.
  - Switch via the menu: The chips appear, and the frame counter keeps running.
  - Back to Simple with a roll loaded: The roll is paused. A photo does not land on it.
  - Look card in the darkroom with all 18 rows (single film as a print, speed for families as 19th).
- **Existing tests that need Pro** switch to Pro in the setup: `HdrChipTest`, `DoubleRollLongTest`, `Stage3UiTest`, `SettingsTest`.
- **Further adjustments:**
  - `PresetFactoryTest` loses the switch between the views.
  - `simpleModeBuildsAPreset` runs in Simple. The full test runs in Pro.
- **Pixel:** switch, special cases when switching, look card in Factory and darkroom, font scale 2.0, dark mode. Then close the app (AGENTS.md).

## 12. Steps

| # | Step | Effort |
|---|---|---|
| 1 | `uiMode` with default according to §2.2, `LocalProMode`, switch in menu and settings, existing tests to Pro. Pro then looks like today | small |
| 2 | Viewfinder in Simple: chips, formats and sliders by mode, `effectiveCapture`, special cases when switching, sheet "+ Anpassungen", menu icon, zoom steps 48 dp | medium |
| 3 | `LookCard` with 18 rows (state of 21.11.2026, originally ten) for Factory and darkroom, "Frisch · Gealtert · Matt", note on Pro, dice with card values only. Pro opens directly with all settings | medium |
| 4 | Settings by level with an area for developers. Gallery, photo view and info sheet by mode | small to medium |
| 5 | Polish: motion, haptics, thumbnail after developing, TalkBack, font scale 2.0, dark mode. Check on the Pixel | small |
