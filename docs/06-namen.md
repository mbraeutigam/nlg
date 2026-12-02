# 06 – Names & Trademarks

**Decision:** NLG uses its own names exclusively. Manufacturer and product names of the models (films, lenses, filters, scanners) do not appear in the product.

## 1. Rules

**Where original names may appear (internal only):**
- in the internal lab database: provenance of the measurement data, datasheets, reference rolls
- in these planning documents (column "Model")

**Where they never appear:**
- app UI, info cards, help and support texts
- preset and pack IDs, file names, asset names, code identifiers (classes, shaders, variables)
- shipped presets and packs, not even as a provenance note (a user can unpack an APK)
- image metadata, recipes, XMP
- store texts, screenshots, marketing, social media

**Further rules:**
- **No risk of confusion:** no names similar in sound or spelling (no "Portrait 400", no "Velvet 50") and no abbreviations made from the initials of a model.
- **No imitation of the presentation (trade dress):** NLG does not imitate color schemes, logos and canister or box designs of the models. The film shelf gets its own design language.
- **Edge printing, notch codes, barcode patterns and frame numbers** are our own design.
- **No comparative statements** ("like film X") in marketing or in the authenticity report. NLG describes the model by type, e.g. "professional portrait color negative film, ISO 400".
- **Process designations** appear descriptively in the UI (color negative, slide, cinema, B/W process). Use common abbreviations only after our own risk assessment.
- **Filters** are named by effect: yellow, orange, red, green, conversion warm/cool with mired value. No manufacturer numbers.
- **Users' own presets** may be named freely. When users share via JSON/QR (paid version only, no community area), the trademark rules also apply to imported names. The import checks them.

## 2. Naming System

### Films

Since 23.11.2026 the scheme is purely descriptive. It uses color character (Warm, Orange, Satt, Hell, Blass, Grün, Blaugrün, Blau, Neon), cinema branch (Kino Tag, Kino Nacht) or black-and-white tone (S/W kühl, S/W neutral, S/W warm), plus the speed. Avoid terms close to real films or profiles: Gold, Portrait, Ultra, Classic, Chrome, Vista, Color Plus and combinations of number and letter.

Each film has a pack name (English, in `index.json` and `film.json`, also in the photo metadata as `Film.packName`) and a German display name. `FilmNames.kt` in core/presets translates family and name when it loads the `FilmLibrary`. Since 24.11.2026 the IDs are descriptive as well (`warm400`, `cinemanight800-halo` …, mapping in the section "IDs since 24.11.2026" below). Before that they were fantasy names (`sienna400`, `kinema800t-halo` …).

Since 14.11.2026 each of the 14 film families exists in exactly four speeds (100, 200, 400, 800), together 60 film presets. Only the reference speed of the family is measured or tuned. `speed_variant()` derives the other levels parametrically (docs/02). Since 23.11.2026 the speed is at the end of the display name ("Kino Tag 200" belongs to the family "Kino Tag". Before that it was "Kinema 200D" in "Kinema D"). The project dropped Sienna 160 (now Warm), Kinema 250D and 500T (including halo) and Viridian 50.

Neon (until 23.11.2026 "SynthWave") names the style instead of a color character. This is the wish of the user.

| Pack name / display | Character | Model (internal) |
|---|---|---|
| **Warm** / Warm 100 / 200 / 400 / 800 (until 23.11.2026 "Sienna". ID `warm…`, formerly `sienna…`) | warm, natural, skin-friendly | DS-01 (200 and 800 derived. Before that DS-02 / DS-03) |
| **Satt** (Saturated) 100 / 200 / 400 / 800 (until 23.11.2026 "Cadmia". ID `saturated…`, formerly `cadmia…`) | rich, luminous colors | DS-04 |
| **Orange** / Orange 100 / 200 / 400 / 800 (until 23.11.2026 "Karneol". ID `orange…`, formerly `karneol…`) | golden, warm tone | DS-05 / DS-06 |
| **Blau** (Blue) 100 / 200 / 400 / 800 (until 23.11.2026 "Lapis". ID `blue…`, formerly `lapis…`) | clear, cool | DS-10 |
| **Neon** / Neon 100 / 200 / 400 / 800 (until 23.11.2026 "SynthWave". ID `neon…`, formerly `synthwave…`) | 80s neon: violet shadows, pink highlights | none, own artistic look (since 21.11.2026) |
| **Rubra** 64 | red earth. The famous reds | V-01 |
| **S/W neutral** (B&W Neutral) 100 / 200 / 400 / 800 (until 23.11.2026 "Graphit". ID `bwneutral…`, formerly `graphit…`) | distinctive, grainy | DS-07 |
| **S/W warm** (B&W Warm) 100 / 200 / 400 / 800 (until 23.11.2026 "Onyx". ID `bwwarm…`, formerly `onyx…`) | smooth, deep black, warm image tone | DS-08 / DS-09 |
| **Kino Tag** (Cinema Day) 100 / 200 / 400 / 800 (until 23.11.2026 "Kinema Day", before that "Kinema 100D … 800D". ID `cinemaday…`, formerly `kinema…d`) | cinema, daylight | DS-12 |
| **Kino Nacht** (Cinema Night) 100 / 200 / 400 / 800, per level also "Glühen" (Glow, without rem-jet layer), e.g. "Kino Nacht 800 Glühen" / "Cinema Night 800 Glow" (until 23.11.2026 "Kinema Night", before that "Kinema 100T … 800T". ID `cinemanight…`, `cinemanight…-halo`, formerly `kinema…t`, `…-halo`) | cinema, tungsten light | DS-11 |
| **Blaugrün** (Teal) 100 / 200 / 400 / 800 (until 23.11.2026 "Malachit", before that "Viridian". ID `teal…`, formerly `viridian…`) | rich, deep teal, landscape | DS-17 |
| **Hell** (Bright) 100 / 200 / 400 / 800 (until 23.11.2026 "Kaolin". ID `bright…`, formerly `kaolin…`) | bright, neutral, pure | DS-19 |
| **Blass** (Pale) 100 / 200 / 400 / 800 (until 23.11.2026 "Celadon". ID `pale…`, formerly `celadon…`) | pale gray-green, pastel | DS-14 |
| **Grün** (Green) 100 / 200 / 400 / 800 (until 23.11.2026 "Jade". ID `green…`, formerly `jade…`) | greenish consumer colors | DS-16 / DS-15 |
| **S/W kühl** (B&W Cool) 100 / 200 / 400 / 800 (until 23.11.2026 "Argent". ID `bwcool…`, formerly `argent…`) | cool silvery, extremely fine grain | DS-20 |
| **Carbon** 400 | carbon | V-02 |
| **Velin** 250 | vellum (parchment). Matte, muted | V-03 |

### IDs since 24.11.2026

The IDs of the films are now descriptive as well. Reasons: Descriptive terms are safer under trademark law than fantasy names, and the IDs no longer carry manufacturer abbreviations like "D" (day) or "T" (tungsten). The cinema IDs are therefore called `cinemaday400` and `cinemanight400`, never "400D" or "400T". The output is called `cinema` (`nlg.print.cinema`, `cinema-print.yaml`, `data/print/cinemaprint`). The mapping applies to all four levels (100, 200, 400, 800), e.g. `warm100` … `warm800`.

| old ID | new ID | display name (German) | pack name (English) |
|---|---|---|---|
| `sienna…` | `warm…` | Warm | Warm |
| `karneol…` | `orange…` | Orange | Orange |
| `cadmia…` | `saturated…` | Satt | Saturated |
| `kaolin…` | `bright…` | Hell | Bright |
| `celadon…` | `pale…` | Blass | Pale |
| `jade…` | `green…` | Grün | Green |
| `viridian…` | `teal…` | Blaugrün | Teal |
| `lapis…` | `blue…` | Blau | Blue |
| `synthwave…` | `neon…` | Neon | Neon |
| `argent…` | `bwcool…` | S/W kühl | B&W Cool |
| `graphit…` | `bwneutral…` | S/W neutral | B&W Neutral |
| `onyx…` | `bwwarm…` | S/W warm | B&W Warm |
| `kinema…d` (e.g. `kinema400d`) | `cinemaday…` (`cinemaday400`) | Kino Tag | Cinema Day |
| `kinema…t` (e.g. `kinema400t`) | `cinemanight…` (`cinemanight400`) | Kino Nacht | Cinema Night |
| `kinema…t-halo` | `cinemanight…-halo` | Kino Nacht Glühen | Cinema Night Glow |
| output `kinema` (`nlg.print.kinema`, `kinema-print.yaml`, `data/print/kinemaprint`) | `cinema` (`nlg.print.cinema`, `cinema-print.yaml`, `data/print/cinemaprint`) | Kinokopie | Cinema Print |

IDs dropped earlier point to the nearest existing films: `sienna160` → `warm200`, `amber200` → `orange200`, `amber400` → `orange400`, `kinema250d` → `cinemaday200`, `kinema500t` → `cinemanight400`, `kinema500t-halo` → `cinemanight400-halo`, `viridian50` → `teal100`.

Old IDs are converted to the new ones via `FilmIds` (`core/presets/src/main/kotlin/app/nlg/core/presets/FilmIds.kt`) when reading recipes, presets, film rolls and settings. Saved recipes, rolls and photos therefore remain valid.

### Lenses

Short, internationally readable terms for the character, plus focal length and speed.

| Name | Association | Model (internal) |
|---|---|---|
| **Norma** 50/1.4 | normal lens, clean | modern 35 mm prime |
| **Aura** 135/2.8 | luminous glow | soft-focus lenses |
| **Satin** 100/2.8 | smooth, creamy | apodization lenses |
| **Perle** 100/2.8 | pearl-like light rings | L-02 (triplet 100/2.8) |
| **Patina** 35/2.8 | aging, vintage | single-coated wide-angle |
| **Flou** ⅛ – 1, **Flou Noir** | "flou artistique", classic photographic term for soft focus | fog and black fog filters |
| **Ovalis** 40 A | oval bokeh discs | anamorphic cinema lenses (13 §3.6) |
| **Inclina** 90 TS | tilted plane of focus | tilt-shift lenses (13 §3.7) |
| **Pertusa** 50 | Latin "perforated" | pinhole camera, zone plate (13 §3.8) |

### Output

| Name | What |
|---|---|
| Neutral-Scan | documented linear inversion |
| Labor-Scan Brillant / Labor-Scan Natürlich (working titles) | lab scan profiles. Assignment and final names follow after the measurement |
| Abzug Glanz / Abzug Seidenmatt | color papers |
| Kinokopie (Cinema print, pack name "Cinema Print", until 23.11.2026 "Kinema Print", ID `nlg.print.cinema`, formerly `nlg.print.kinema`) | cinema print film |

Descriptive names (Neutral-Scan, Abzug Glanz, since 23.11.2026 also all films) get a localized name. Proper names (Norma) do not. The output "Cinema Print" is descriptive since 23.11.2026 and gets a localized name (English "Cinema print", German "Kinokopie").

### IDs

`nlg.film.warm400`, `nlg.film.cinemaday200` (Kino Tag 200), `nlg.lens.norma50`, `nlg.scan.neutral`. The IDs stay stable even if a display name has to be changed after the trademark search. Old recipes then keep working.

## 3. Trademark Search

**Preliminary search 24.10.2026** (TMview: DPMA, EUIPO, WIPO, USPTO, UKIPO. Classes 9, 42 and 1. Registered and applied-for marks. Plus a web search for apps and lenses). The operator assesses the risk themselves.

**Search 12.11.2026** (web search, risk is our own assessment): Amber high, Ocellus medium–high, Helix medium, therefore renamed (Karneol, Pupilla, Cochlea). Vesper, Orbis, Rhombus, Iris, Kinema and NLG: low risk, stay. The project could not do register queries at EUIPO, DPMA and TMview automatically. The user checks the new and the kept names themselves in TMview (classes 9, 42, 1). Karneol, Pupilla and Cochlea are working titles and still unchecked in the registers.

**Changeover 23.11.2026:** All films carry purely descriptive names (§2). Descriptive terms are considerably safer under trademark law than fantasy names. This is no guarantee. This change also replaces Kinema Day/Night and Malachit, which the project introduced the same day. The IDs stayed at the time (descriptive since 24.11.2026, see above). The pack is re-signed. The photo metadata use the fixed English pack name.

| Name | Result | Reason |
|---|---|---|
| Linea (working title) | **discarded** | "LINEA" registered several times in class 9 (EUIPO and WIPO in cl. 9/42, USPTO, UKIPO). In addition, an industrial camera series has this name |
| Plana (working title) | **discarded** | Confusion with a lens mark (DPMA since 1897, EUIPO, WIPO, USPTO). In addition "PLANA" in cl. 9 (WIPO, UKIPO) |
| Obscura (working title) | **discarded** | "Obscura" registered in cl. 9 (DPMA, USPTO, INPI). A widespread camera app has the same name |
| Obliqua (candidate) | discarded | "OBLIQUE" registered in cl. 9 for a camera manufacturer (EUIPO, UKIPO). Camera app "Oblique" |
| Strata, Minima, Clina, Punctum, Ellipsa, Stenopa (candidates) | discarded | marks of the same name in cl. 9/42, or an application "STENOPE" in cl. 9/42 |
| Sonor (working title) | discarded 11.11.2026 | similar in sound to a lens name on the blocklist. Replaced by Lenis (working title, unchecked). ID `sonor` stays (assessment without search) |
| Penta (working title) | discarded 11.11.2026 | word beginning of a camera manufacturer. Replaced by Quinta (working title, unchecked). ID `penta` stays (assessment without search) |
| Amber (film) | discarded 12.11.2026 | Trademark collision, search 12.11.2026: a real film series of this name on the market (risk high). Replaced by Karneol (working title, unchecked). ID since 14.11.2026 `karneol100` … `karneol800`, since 24.11.2026 `orange100` … `orange800`. The app redirects the old IDs `amber200` and `amber400` to `orange200` and `orange400` when it reads them |
| Ocellus (bokeh lens) | discarded 12.11.2026 | Trademark collision, search 12.11.2026: registered mark OCELLUS in class 9 (risk medium–high). Replaced by Pupilla (working title, unchecked). ID `ocellus` stays |
| Helix (bokeh lens) | discarded 12.11.2026 | Trademark collision, search 12.11.2026: cinema lens series with this name (risk medium). Replaced by Cochlea (working title, unchecked). ID `helix` stays |
| Kinema 100T … 800T, 800T Halo etc. (film) | discarded 23.11.2026 | Search 23.11.2026 (web search only, no register lookup, directories returned HTTP 403): "800T" is registered in the USA as a mark of a US film manufacturer. This manufacturer took action against other film providers in 2023. Whether this also affects apps is open. First replaced by Kinema Night, the same day by Kino Nacht 100 … 800 (pack name Cinema Night, halo: "Kino Nacht 800 Glühen" / "Cinema Night 800 Glow"). IDs at the time `kinema100t` … `kinema800t` and `…-halo` (since 24.11.2026 `cinemanight100` … `cinemanight800` and `…-halo`) |
| Kinema 100D … 800D (film) | discarded 23.11.2026 | "400D" is a product of a film manufacturer (search 23.11.2026, web search only). First replaced by Kinema Day, the same day by Kino Tag 100 … 800 (Cinema Day). IDs at the time `kinema100d` … `kinema800d` (since 24.11.2026 `cinemaday100` … `cinemaday800`) |
| Viridian (film) | discarded 23.11.2026 | Search 23.11.2026 (web search only): US application VIRIDIAN ENTERTAINMENT (no. 88117488), which also names software for photos. Status unchecked. First replaced by Malachit, the same day by Blaugrün (Teal). IDs at the time `viridian100` … `viridian800` (since 24.11.2026 `teal100` … `teal800`) |
| Argent (film) | discarded 23.11.2026 | same initial letter and same number as a model (Argent 100). Replaced by S/W kühl (B&W Cool). ID at the time `argent…` (since 24.11.2026 `bwcool…`) |
| Sienna, Karneol, Cadmia, Kaolin, Celadon, Jade, Lapis, SynthWave, Graphit, Onyx (film) | replaced 23.11.2026 | Precaution: descriptive names (Warm, Orange, Satt, Hell, Blass, Grün, Blau, Neon, S/W neutral, S/W warm) replace the fantasy names. IDs at the time unchanged (descriptive since 24.11.2026, see above). Register check of these names no longer applies |
| Kinema Print (output) | discarded 23.11.2026 | Renamed to "Cinema Print" (display "Cinema print" / "Kinokopie") so that the output is descriptive too. IDs at the time unchanged (`kinema`, `nlg.print.kinema`, `kinema-print.yaml`. Since 24.11.2026 `cinema`, `nlg.print.cinema`, `cinema-print.yaml`). The pack is re-signed |
| NLG (app name) | kept, unchecked | Search 23.11.2026: the web search found no relevant hit. This is not a register check |
| Vesper, Orbis, Rhombus, Iris, Kinema, NLG | kept | low risk, search 12.11.2026 (web search). The register check in TMview by the user is still open |
| **Ovalis** | **free** | no mark of the same name. Residual risk: "Novalis" (cl. 9/10, medical technology), close in sound, other goods. Fallback name: **Latera** (free) |
| **Inclina** | **free** | no mark in cl. 9/42, no products. Fallback name: **Declina** (free) |
| **Pertusa** | **free** | no mark in the offices and classes checked, no products. Fallback name: **Camerula** (free) |

The remaining names from §2 (films, lenses, output) have not been checked yet. On 24.10.2026, after about 20 searches, the operator of TMview blocked the bulk query (protection against automated queries). Continue by hand, with one search in TMview per name with classes 9, 42 and 1. For the film names, use specifically class 1 (photographic films). Check first the names of common words (Aura, Satin, Carbon). Most registrations are to be expected there. Since 23.11.2026 Onyx and Jade are replaced.

## 4. Next Steps

1. **Trademark search** for the remaining names (DPMA, EUIPO, USPTO, WIPO, procedure as in §3). Search these classes:
   - class 9 (software, cameras, lenses)
   - class 42 (online services)
   - class 1 (photographic films), because of the proximity to photographic material
2. Check small film manufacturers and relaunches specifically. There are many new film brands.
3. Keep one or two fallback names ready for each name.
4. Secure domains and store names where sensible.
5. No comparative statements in the authenticity report (02, §8). Describe the model by type.
6. **Names still unchecked** (inventory 11.11.2026, docs/36 "Bestandsaufnahme 11.11.2026", all unchecked, trademark search open):
   - Status 23.11.2026: The film names are purely descriptive (§3). This does not remove the risk but is considerably safer than fantasy names. Since 23.11.2026 the output is called "Cinema Print" (display "Cinema print" / "Kinokopie"). The check of the app name NLG remains open (web search 23.11.2026: no relevant hit, no register check). The user checks it themselves in the USPTO trademark search (classes 1, 9, 42).
   - Several bokeh names that could resemble known marks (Gemini, Satin, Chroma, Luna, Tessella, Nimbus). The project renamed Ocellus and Helix (§3). Iris: web search 12.11.2026 low risk, TMview check open.
   - Quinta and Lenis as new working titles (§3).
   - Pupilla and Cochlea as new working titles (§3), to be checked in TMview.
   - Instant-photo frame (switched to own proportions on 23.11.2026, distance from the protected design). The XMP namespace with a domain whose ownership is not proven remains open.
   - App name: web search 12.11.2026 low risk, TMview check open.
