# 17 · Preset Carousel in the Viewfinder

Plan dated 03.11.2026. The preset bar of the simple view (docs/14 §2) becomes a carousel. The center is the selection. The viewfinder image follows the entry that is currently in the center already **while swiping**, not only after letting go or tapping. This plan supplements docs/14 §2 (preset bar) and docs/07 §6 (switching presets, pre-baked neighbors).

## 1. Goal and scope

- **Goal:** Compare looks by running the thumb over the bar. The image changes along with it, like a dial. Slow dragging shows every entry. Fast swiping lands on the target without flicker.
- **Stays the same:** Order (own presets, then films, "+ Neu" (+ New) at the end). Long press opens the Presets Factory (docs/15 §2). Crossfade on switching (≈ 150 ms). There is no "no film" in the simple view.
- **Not part of this plan:**
  - Swiping over the viewfinder image itself. Docs/07 §6 mentions it as a possibility. It collides with focus, lock and zoom, and may come later as a setting.
  - Carousel in the Factory (film cards stay, docs/15).
  - Endless loop (the order has a meaning, start and end stay visible).

## 2. Starting point

- **UI** (`SimpleViewfinder.kt`, `PresetStrip`): `LazyRow` without snapping. Only tapping selects. Swiping merely scrolls, and afterwards `LaunchedEffect(selectedIndex)` brings the selected entry to the center. So the implementation already deviates from docs/14 §2 today ("swiping or tapping selects").
- **Selection** (`FilmState.choosePlain` / `chooseUser`): Every selection starts its own coroutine that waits on `filmLock` in the `ViewfinderController`. If five requests arrive in quick succession, the app bakes and shows **all five** one after the other. Only the last one is correct. Swiping over ten entries would mean 1–2 s of lag.
- **Baking** (`Viewfinder.setFilmFromPack` → `Pack::bake` + `Viewfinder::set_film`): on the Pixel 70–210 ms per film (docs/12, measurement 02.11.2026), in the emulator 0.1–0.5 s. Baking (CPU) and applying (GPU) run in one call. The app does not keep the results.
- **Applying** (`set_film`): `vkDeviceWaitIdle`. The app discards and rebuilds the film pipelines. The previous film stays for the crossfade. This is irrelevant with rare switches. With a switch every 100–200 ms it is a noticeable stall of the viewfinder.
- **Pre-baked neighbors** (docs/07 §6) are planned but not implemented.

## 3. Operation

```
         ┌──────────────────────────────────────┐
  Edge   │ Mein Look  Warm 400 ⟦Grün 200⟧ Kino Nacht 400  S/W neutral … │  Edge
 fades   │                         ▲                      │ fades
         └─────────────────────────┼────────────────────┘
                          fixed center = selection
```

- **Fixed center:** The bright pill stays fixed in the center of the bar. The names pass under it. The pill softly adapts its width to the name currently in the center. Towards the edge the names become paler (gradient over ≈ 15% of the width per side).
- **Snapping:** After letting go, the bar snaps to the nearest entry (snap to the center). The first and last entry can be in the center (inner padding left and right of half the bar width each).
- **Center = selection:** The entry whose center is closest to the pill is the **candidate**. The viewfinder image follows the candidate (§4.2). After snapping, the candidate is the selection. The name then appears once as a hint (not while swiping, because it is in the pill).
- **Haptics:** a light tick when a new entry reaches the center (`HapticFeedbackType.SegmentTick`, older Android versions `TextHandleMove`). It follows the system setting for touch feedback.
- **Tapping** an entry scrolls it animated into the center. The entries in between are **not** shown. The target is immediately the tapped entry.
- **Long press:** as before Factory (edit own preset, film as a starting point).
- **"+ Neu" (+ New):** stays the last entry but never changes the look. If it is in the center, the viewfinder stays at the last preset. The pill shows "+ Neu" outlined instead of filled. Tapping opens the Factory.
- **Shutter release while swiping:** The photo gets the look currently visible in the viewfinder (the baked selection in the controller, `selection`), not the candidate. What you see is what the app develops.
- **Accessibility:** TalkBack reads the bar as a selection with "entry n of m". Swiping with one finger up/down jumps to the next/previous entry (semantics `setProgress` or custom actions "Nächstes Preset" (next preset), "Voriges Preset" (previous preset)).

### 3.1 ISO gesture (24.11.2026)

Pressing on the pill and dragging vertically changes the sensitivity within the film family (100/200/400/800).

- **Direction and distance:** Dragging up = higher, down = lower sensitivity (reversed on 25.11.2026). The scale shows the highest step at the top. One step corresponds to 28 dp (`ISO_STEP`). If the horizontal motion dominates, it remains the swiping of the bar. Tapping (strength control) and long press (Factory) stay unchanged.
- **Scale:** While dragging, a scale appears above the pill as a popup (highest step at the top, exactly 28 dp per row). The marker follows the finger continuously. The step changes at half the distance (rounding). Haptics: a light tick per step, a more distinct one at the end of the scale.
- **Films only:** With own presets only the hint "Empfindlichkeit nur bei Filmen" (sensitivity only for films) appears.
- **Look stays:** `FilmState.chooseSpeed` only swaps the film. Output (if present), light, filter, aging, cross, adjustments, strength and controls stay. The family is remembered. Variants stay in their variant (`FilmFamilies.speedLadder`, `speedStep`).
- **Pre-baking:** When the gesture starts, the app pre-bakes the neighboring steps (`FilmState.lookWith`, cf. §4.3) so that the viewfinder image follows the marker immediately.
- **Accessibility:** TalkBack offers the actions "Empfindlichkeit höher" (sensitivity higher) and "Empfindlichkeit niedriger" (sensitivity lower).

## 4. Implementation

### 4.1 UI (`feature/viewfinder`)

- `PresetStrip` → `PresetCarousel` (own file `PresetCarousel.kt`, so `SimpleViewfinder.kt` gets smaller). `LazyRow` with `rememberSnapFlingBehavior(SnapLayoutInfoProvider(list, SnapPosition.Center))` and `contentPadding` of half the bar width each.
- **Candidate** as `derivedStateOf` from `list.layoutInfo`: entry with the smallest distance of its center to the center of the viewport. The calculation is a pure function (`carouselCenter(items, viewportWidth)`) so that it runs in the JVM test.
- **Candidate → selection:** `snapshotFlow { candidate }.distinctUntilChanged()` calls `f.follow(entry)` (§4.2). If the motion comes from a tap (flag `programmatic` during `animateScrollToItem`), the app skips intermediate candidates.
- **No feedback loop:** If the selection changes from outside (start, full view, Factory, saved preset), the bar scrolls to the selection. It does this only if `!list.isScrollInProgress`, and without itself triggering a selection again.
- **Pill** as its own layer behind the list (fixed center, width via `animateDpAsState` from the width of the candidate). The entries no longer draw their own background. Only the text color changes.
- Edge gradient with `graphicsLayer { compositingStrategy = Offscreen }` and a `drawWithContent` gradient (`BlendMode.DstIn`).

### 4.2 Selection follows, the last one wins (`FilmState`)

- New function `follow(entry)`: it sets the wish (film or own preset) and hands it to a **single** worker instead of starting a coroutine per selection.
- **Worker:** `MutableStateFlow<Wish?>` with one collector. While a bake is running, every new wish overwrites the previous one. When the bake is done, the worker takes the **newest** wish. Intermediate states are dropped. A running bake is not aborted (native call, ≤ 0.2 s). The app shows its result only if it still matches the wish, as today in `apply` (`current()`).
- **Rule for the candidate** (against flicker with fast swiping):
  1. If the candidate is available pre-baked (§4.3): adopt immediately.
  2. Otherwise adopt as soon as it has been the candidate for **80 ms** or the bar stands still.
  3. On snapping always adopt.
  So slow dragging shows every entry. A fast swipe shows only pre-baked entries and the target.
- `choosePlain`, `chooseUser` and `apply` run through the same worker. The Factory and the full view therefore also benefit from the coalescing. The merging of the controls (values shifted during baking stay, `edits`) stays unchanged. Since 14.12.2026 the bar keeps the effects of the look, and every control moved during the baking stays (docs/51 §9.3).
- Brightness and shadows: as today (new film → its default values. Own preset → its saved values).

### 4.3 Pre-baking with cache (engine, controller)

- **Engine:** Separate baking and applying. The new C API `nlg_viewfinder_prebake(v, pack, film, output, cct, …, adjust)` bakes `PreviewTables` and puts them into an LRU cache in the `nlg_viewfinder` (key: film, output, color temperature, filter, aging, cross, adjustment JSON). `nlg_viewfinder_set_film_pack` looks there first. A hit then costs only the applying. The cache is thread-safe (own mutex). Baking may run in parallel to the viewfinder, but not in parallel to a second bake.
- **Size:** at most 6 entries. Measure the size per table set (estimated 1–2 MB). Target ≤ 16 MB in total. Clear on `onTrimMemory`.
- **Kotlin:** `Viewfinder.prebake(...)` and `ViewfinderController.prebake(selection)`. Use a low-priority coroutine (own single-thread dispatcher) so that pre-baking never runs ahead of a real wish. A real wish has priority via `filmLock`.
- **What gets pre-baked:**
  - As soon as the finger touches the bar: the neighbors ±1 of the current selection.
  - After snapping: ±2 around the new selection.
  - During a fast swipe nothing (CPU free for the UI).
  - With a fast swipe with a known target (target of the snap fling) the target first.
- **Light:** The key contains the color temperature, rounded to 10 mired (same threshold as the light tracking, docs/12 §9). If the viewfinder follows the light, older entries expire. Pre-baking always uses the current estimate.
- **Energy** (docs/07, 08): Pre-baking only in the context of an interaction with the bar, never at rest. "Live-Vorschau: Aus" (live preview: off) bakes nothing ahead. "Sparsam" (economical) bakes only ±1. At thermal state "SEVERE" there is no pre-baking.

### 4.4 Applying without a stall (engine, only after measurement)

- Today `set_film` stops the GPU with `vkDeviceWaitIdle` and rebuilds the film pipelines. If all films have the same set layout (same table sizes), the pipeline stays and only the descriptor sets change. The app releases the old buffers only when the fence of the last frame that uses them signals (deferred deletion instead of waiting).
- Additionally `VkPipelineCache`, in case the layouts do differ (creative blocks with their own tables).
- **Crossfade in quick succession:** If a switch comes during a crossfade, `set_film` today discards the running one (small jump). Instead, the app does not reproduce the currently shown blend state. The new crossfade starts at the film with the larger share (from 50% progress the new one, otherwise the old one). There is no third film pass.
- Only implement if the measurement on the Pixel (§5) shows dropped frames while swiping.

### 4.5 Counters

- `Viewfinder.Stats` gets `filmChanges` (applying a film) and `prebakeHits` / `prebakeMisses`. They serve tests and the camera report.

## 5. Targets and measurement

| Quantity | Target |
|---|---|
| Candidate pre-baked → new image visible | ≤ 50 ms (then 150 ms crossfade) |
| Candidate not pre-baked → new image | ≤ bake time + 50 ms (Pixel ≤ 260 ms) |
| Lag after snapping | at most one bake (no queue) |
| Dropped frames while swiping (Pixel, 30 fps) | ≤ 1 per switch |
| Cache | ≤ 6 entries, ≤ 16 MB |
| Pre-baking at rest | none |

Measurement on the Pixel: drag slowly over 8 entries ten times and do ten fast swipes. Take the frame rate and `lastMs` from `Stats`. Take the latency from timestamps (candidate set → first frame with `filmChanges` increased).

## 6. Tests

- **JVM:**
  - `FilmFamiliesTest` (`speedLadder`, `speedStep`: family, variants, holding at the end).
  - `carouselCenter` (center, edges, entries of unequal width, empty list).
  - Worker in `FilmState` with a test controller (five fast wishes → at most two bakes, last result = last wish, late result of an old wish is not shown).
  - Rule for the candidate (pre-baked immediately, otherwise 80 ms).
  - Key with rounding to 10 mired.
- **Native:** `prebake` + applying from the cache yields the same tables as direct baking (bit-identical). LRU evicts the oldest. New key at a different color temperature.
- **Instrumented** (`SimpleViewfinderTest`):
  - Dragging over three entries → `selectedFilm` is the entry in the center, `filmChanges` ≤ number of entries passed + 1.
  - Tapping the fifth entry → exactly one switch.
  - Snapping onto "+ Neu" does not change the film.
  - Photo while swiping carries the shown film in the recipe.
  - Selection from the Factory scrolls the bar without triggering a second switch.
  - `PresetCarouselTest.verticalDragOnThePillChangesTheSpeed`: vertical dragging on the pill changes the sensitivity (§3.1).
  - `accessibilityActionsStepThroughThePresets` checks only the first two actions (next/previous preset).
- **Pixel:** Measurement per §5, haptics, TalkBack.

## 7. Steps and effort

1. **Carousel and "the last one wins":** `PresetCarousel` with snap, fixed pill, edge gradient, haptics, candidate. Worker in `FilmState` with the 80 ms rule. Without pre-baking the image follows already during slow dragging. – small to medium.
2. **Pre-baking:** C API and LRU cache, `prebake` in Kotlin, control per §4.3, counters. – medium.
3. **Tests** per §6 (JVM, native, emulator). – small.
4. **Measurement on the Pixel.** Afterwards, if needed, applying without a stall (§4.4). – medium (Vulkan).
5. Bring docs/14 §2 and docs/07 §6 up to date.

Steps 1–3 can be complete without a device. Only the Pixel shows whether §4.4 is needed and whether 80 ms and ±2 neighbors fit.

**Status 03.11.2026:** Steps 1–3 and 5 are implemented. Step 4 (Pixel) is measured. Haptics, TalkBack and dropped frames by hand are still open.
- Step 1: `PresetCarousel.kt` (snap to the center, fixed pill with the width of the candidate, edge gradient, `SegmentTick` per entry, accessibility with position and actions). `LatestWins` in `FilmState`: one worker, waiting wishes are dropped. Tested in the emulator: slow dragging changes the look along, snapping shows the name, "+ Neu" in the center only outlined, look stays.
- Step 2: `film/bake_cache.h` (LRU, 6 entries, light in steps of 10 mired), C API `nlg_viewfinder_prebake_film_pack`, `…_film_pack_ready`, `…_clear_prebaked`. `set_film_pack` takes hits from the cache and stores freshly baked results there (swiping back is thus also a hit). Pre-baking runs on its own thread in parallel to the real baking (`Pack::bake` is const). Counters `filmChanges`, `prebakeHits`, `prebakeMisses`. Control: dragging begins → ±1, snapping or tapping → ±2. With "Aus" (off) and thermal SEVERE the app pre-bakes nothing. With "Sparsam" (economical) it pre-bakes only two. When the camera stops, the cache is cleared. `FilmLibrary.prepare` is now synchronized.
- Step 3:
  - JVM (`PresetCarouselTest`: candidate, neighbors, `LatestWins`).
  - Native (`test_bake_cache.cpp`: LRU, key, pre-baking in parallel to applying with a hit, same tables).
  - Instrumented `PresetCarouselTest` (tapping = exactly one switch, swiping follows the center with at most one switch per entry, neighbor afterwards as a hit).
- Emulator (Shoot_API37, 03.11.2026): Switch to a pre-baked look 24 ms, fresh baking 0.5–2.5 s (software GPU, two emulators on the machine). The log `nlg.viewfinder` shows time and "(vorgebacken)" (pre-baked) per switch. The Pixel measurement will use this log.
- Fixed while testing: The carousel read the state from `rememberUpdatedState` in the composition. Every composition wrote a new list and triggered the next one (endless loop, Compose never at rest). Also, between letting go and snapping the list briefly reports "stands still". Snapping now counts only after 60 ms of standstill.
- Not implemented: Pre-baking the target of the momentum first (would need its own fling behavior). Applying without a stall (§4.4) only after the measurement. The size of a table set is not yet measured.
- **Pixel 11 Pro (03.11.2026, `PresetCarouselTest`, log `nlg.viewfinder`):** Switch to a pre-baked look 17–28 ms, fresh baking 75–131 ms, pre-baking 35–136 ms per look. All targets from §5 are met, so applying without a stall (§4.4) is not needed. Found and fixed: If the carousel snapped while exactly this look was still in pre-baking, the applying baked a second time (98 instead of ≈ 20 ms). Now it waits for the running pre-bake (`ViewfinderController.prebaking`, key like `bake_key`, at most 300 ms). The viewfinder frame rate was ≈ 24 fps as without the carousel (quality level L1, frame 40–42 ms). Dropped frames per switch, haptics and TalkBack are still to be checked by hand.
- Seen on the Pixel and fixed: The margin of the list was half the width of the bar. With the first and last entry, only the edge came under the pill, and the name sat beside it. Now the margin is half the width minus half the width of the first or last entry (measured with `onSizeChanged`). Haptics and smooth switching confirmed by hand on the Pixel.
- Accessibility tested automatically on the Pixel (`PresetCarouselTest.accessibilityActionsStepThroughThePresets`: announcement with position, "Nächstes/Voriges Preset" (next/previous preset) selects and centers). A run with TalkBack switched on by hand is still pending.
- Addendum: The margin widths now come from the text width (`rememberTextMeasurer`), not from the display. With measured widths, after swiping back from the preset settings, the list stood half an entry width beside the pill (the first entry was not visible). The app corrected the margin later and shifted everything.
