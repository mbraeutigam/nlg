# 38 – Viewfinder: Latency and Stutter

Plan of 8.11.2026, after a question from the user: Does multithreading lower the latency in the viewfinder? In addition, he reports stutter when he pans quickly.

**Basis:**
- docs/07: live preview, goal "additional latency ≤ 1 frame", frame pacing (Swappy).
- docs/32: speed and battery, measurement plan phase 0, quality governor.
- docs/34: Simple and Pro (the viewfinder applies in both modes).

**Insight:** More CPU threads bring little.
- The viewfinder computation already runs on the GPU.
- Baking the film tables already runs on its own threads.
- The slowdown comes from synchronous wait points on the GPU and from a deep display queue.

## 1. Current state (from the code)

### 1.1 Camera

`core/camera/.../ViewfinderCamera.kt`:
- `ImageReader` PRIVATE, `MAX_IMAGES = 4`, `USAGE_GPU_SAMPLED_IMAGE`.
- In the listener: `acquireLatestImage()`, then `onFrame(buffer, timestamp)` synchronously.
- Then `buffer.close()` and `image.close()`. The buffer thus goes back to the camera only after `frame()` returns.

### 1.2 Engine

`engine/src/viewfinder/viewfinder.cpp`:

| Place | Behavior | Consequence |
|---|---|---|
| `Viewfinder::frame()` | holds `mutex_` for the whole frame. It imports the AHardwareBuffer as a VkImage with a cache (`import()`, `kMaxImports`) and has one pipeline per format | State changes (film, light) wait for the whole frame |
| One frame at a time | after `vkQueueSubmit` + `vkQueuePresentKHR`, the camera thread waits for the GPU with `vkWaitForFences(fence_)` (≈ line 840). Comment: "buffer goes back to the camera after this call" | CPU and GPU work alternately, not overlapping |
| Swapchain (≈ 237–251) | `minImageCount = max(caps.minImageCount, 3)`, `VK_PRESENT_MODE_FIFO_KHR` | up to two display cycles of additional delay |
| Frame pacing | docs/07 plans Swappy, but the code does not include it | uneven intervals (judder) possible |
| `set_film()` (≈ 977) | under `mutex_`: `vkDeviceWaitIdle`. The code destroys the film pipelines (rebuilt in the next frame). It creates a new `FilmPass` with upload of the tables and a new `FilmExtras` | **The viewfinder stops.** This also applies when rebaking because of a light change |
| End of the cross-fade (≈ 630) | 150 ms, at most 4 frames, then `vkQueueWaitIdle` | another stop after every film change |
| Swapchain rebuild (≈ 257, 323, 523) | `vkDeviceWaitIdle` | rare, uncritical |

### 1.3 Measurement and control

- Engine: `stats_.last_ms`, `stats_.mean_ms` (moving), `frames`, `dropped`.
- Kotlin: `ViewfinderDiagnostics`, `QualityGovernor` (levels L0–L3 by frame time, hysteresis 1.5 s / 10 s).
- The frame time says nothing about wait times and display intervals. The measurement for this is missing (phase 0).

### 1.4 Already implemented

Commit `f52f6ca` (8.11.2026): The viewfinder does not track the light while panning (gyro > 0.3 rad/s, then 1.2 s of calm). Every rebake ran via `set_film()` and stopped the viewfinder. The device has not yet confirmed this. Phase 0 checks it.

## 2. Goals

| Goal | Value |
|---|---|
| Additional processing latency | ≤ 1 frame (docs/07) |
| Stutter when panning | no intervals > 1.5 × cycle |
| Stutter on film change (carousel, light) | no intervals > 1.5 × cycle |
| Battery and heat | not worse (docs/32) |
| Photo | unchanged, bit-identical |

## 3. Phase 0: Measure (first, on the Pixel 11 Pro)

**Latency "camera → display":**
- Compare the sensor timestamp (`image.timestamp`, CLOCK_BOOTTIME) with the time of display.
- Ways: `VK_GOOGLE_display_timing`, if available. Otherwise a rough value: time to the end of `vkQueuePresentKHR` plus display cycle.
- Also measure the total latency optically: the phone films a running millisecond clock on a second screen. The difference is in the photo.

**Split the frame times:**

| Measured value | How |
|---|---|
| CPU recording | Time in `frame()` until `vkQueueSubmit` |
| Waiting for the fence | Time in `vkWaitForFences` |
| GPU time | Timestamp queries |
| Duration of `set_film()` | Time under `mutex_` |
| First frame after film change | Pipeline rebuild |

**Count stutter:**
- Intervals of the displayed frames > 1.5 × cycle when panning.
- Log the gyro trace as well.
- Repeat before and after each stage.

**Tools:**
- Probe test like `ViewfinderCostProbe`, via `am instrument`, with output as a table.
- Systrace/Perfetto for individual cases.

## 4. Stage 1: Remove hard stops on film change

This stage gives the biggest gain against the stutter.

1. **Film change without `vkDeviceWaitIdle`.**
   - Prepare the new `FilmPass` and tables outside `mutex_`.
   - The upload runs via its own transfer commands with its own fence.
   - Under the lock, swap only pointers.
2. **Deferred release ("deferred deletion").**
   - Put old resources into a list with the frame number or the fence of the last frame that used them.
   - Release them as soon as the GPU signals this fence.
3. **Spare the pipelines.**
   - Do not destroy the film pipelines if the set layout stays the same (same film, different light).
   - Otherwise build the new pipeline in advance, with `VkPipelineCache` (on disk). The frame path then compiles no shader.
4. **End of the cross-fade without `vkQueueWaitIdle`.** Release the old cross-fade resources deferred, too.
5. **Optional:** Write tables with the same layout into existing textures (double buffer) instead of creating new ones.

## 5. Stage 2: Two frames in flight at the same time

- Own command buffers, semaphores and fence per frame, two in circulation.
- The camera thread does not wait for the GPU of the current frame. It waits at most for the frame before.
- **Return the camera buffer only after the GPU signals its fence:**
  - Engine: `AHardwareBuffer_acquire`, release at the next frame after the fence.
  - Kotlin: `image.close()` deferred, or callback from the engine.
  - Limit: `MAX_IMAGES = 4` suffices for 2 in flight + 1 at the camera. Check whether the camera skips frames.
- `mutex_` protects only state changes. It no longer protects the whole GPU wait time.

## 6. Stage 3: Shorten the display queue

| Measure | Content | Check |
|---|---|---|
| Present mode | `MAILBOX`, if supported (the newest image replaces the waiting one). Otherwise `FIFO` with 2 images where `minImageCount` allows it | Tearing, stutter, battery |
| Frame pacing | Match camera frame rate (30/60 fps) and display (up to 120 Hz) with Swappy or `setFrameRate` on the surface | even intervals, no judder |

## 7. Stage 4: CPU threads (only if the measurement justifies it)

- Recording the command buffers is small. A second thread pays off only if phase 0 shows that CPU time dominates in the frame.
- Pre-baking (carousel) and rebaking already run on their own threads. Check that they do not slow down the camera thread through locks or CPU load. Check the thread priority. `PerformanceHintManager` is already there.

## 8. Steps

| No. | Step | Effort |
|---|---|---|
| 0 | Measure | small |
| 1 | Film change without stop | medium |
| 2 | Pipelining (two frames) | medium to large |
| 3 | Present mode and pacing | small |
| 4 | CPU threads | only if needed |

**Order by gain for the reported stutter:** 0 → 1 → 3 → 2. We measure and commit each stage individually.

## 9. Risks

| Risk | Countermeasure |
|---|---|
| Synchronization errors (image flickers, validation error) | Vulkan validation layers in the debug build, device tests |
| Lifetime of imported camera buffers | Release only after the fence, test with fast film change |
| Device variety (present modes) | Fall back to `FIFO`, query the capabilities |
| More memory through two frames in flight | Measure memory in phase 0 and afterwards |
| No evidence of the gain without measurement | Phase 0 before every change, measurement after every stage |

## 10. Tests

- **Engine tests:** film change without stop, deferred release.
- **Device tests** via `am instrument` (only the affected ones, no full suite):
  - probe with frame intervals,
  - pan with gyro trace,
  - film change in the carousel.
- **Visual check** on the Pixel.
- Afterwards close the app on the phone (AGENTS.md).

## 11. Decisions (user, 8.11.2026)

| No. | Question | Decision |
|---|---|---|
| 1 | `MAILBOX` even at higher battery consumption? | Yes, as long as the consumption rises by at most 5 % (measured). |
| 2 | Target frame rate of the viewfinder on the Pixel | by level: 60 fps in bright light, otherwise 30 fps, as today |
| 3 | Order | 0 → 1 → 3 → 2 (stage 4 only if needed) |

## 12. Measurements and implementation (8.11.2026, Pixel 11 Pro)

| Step | Result |
|---|---|
| Phase 0 | Measurement points in the engine (film change, pipeline build, long frames, gaps, 5 s statistics). Film change 21–45 ms under the lock, pipeline build < 2 ms (cache), 1–3 long frames during the cross-fade. |
| Cause of stutter 1 | The viewfinder dropped to 15 fps 10 s after the last touch. This also happened when panning without touching. Fix: movement (gyro > 0.15 rad/s) counts as interaction. |
| Cause of stutter 2 | The viewfinder image shared the camera thread with the raw ring buffer, light metering and faces. It had 88 gaps in 45 s. Fix: own thread "nlg-preview" with display priority. The result was 2 gaps and a constant 30.0 fps. The user confirmed this ("much better"). |
| Quality control | The control also steps down if > 15 % of the frames are above 30 ms (warm device: mean 25 ms, a quarter > 30 ms). |
| Stage 3 | MAILBOX (5 images, minimum count of the device) as default. Battery comparison, two runs of 60 s each: FIFO 918 mA, MAILBOX 906 mA on average. This is within the 5 % limit. Debug switch `debug.nlg.present=fifo` for the old mode. |
| Stage 1 | Implemented (film change without stop). The code now builds the new FilmPass and the FilmExtras before the viewfinder lock and swaps them under the lock. `vkDeviceWaitIdle` in `set_film` and `vkQueueWaitIdle` at the end of the cross-fade are gone. `frame()` waits for its fence every time, so the old film is no longer in use at the swap. A shared queue mutex (`vk::queue_mutex`) protects `vkQueueSubmit`, `vkQueuePresentKHR` and the remaining `vkDeviceWaitIdle` calls, because several threads can use the Vulkan queue (OneShot uploads, offscreen renderer). Measured on the Pixel: film change 0.0 ms under the lock (before 21–45 ms). The device tests PresetFactoryTest, Stage3UiTest and UiModeTest pass. `PresetCarouselTest#tapJumpsWithoutIntermediateLooks` sometimes fails. It already failed in 5 of 5 runs in the state without stage 1. The cause is therefore older and separate (open). |
| Stage 2 | Still deferred (decision: "implement only stage 1"). Resume it only if new measurements demand it. |
| Carousel test (9.11.2026) | The "5 of 5" are out of date. 6ad5abe and 200dddb fixed two test errors (target variant invisible, second bake after the first light). For the remaining occasional failures, the code analysis gives an assumption. The device has not confirmed it. Light tracking rebakes the current film shortly before or during the tap, and `filmChanges` counts that too. The test then sees a delta of 2. Proposal: record the baked film ids and check that only start and target film occur. Control test: run under constant light. |
| Carousel test, cause (9.11.2026) | Found and fixed: The bar creates entries outside the screen in advance without placing them (bounds: empty rectangle at 0). The check "lies entirely within the bar" was true for them. The test picked an invisible entry and tapped into the void. No tap arrived in the app (proven with diagnostic lines, removed afterwards). The helper function `inBar` checks `isPlaced` and width > 0. `tapVisible` and `visibleFilmAt` use it. On the Pixel: `tapJumpsWithoutIntermediateLooks` 5 of 5 green, whole class 4 of 5 runs green. The one failure came from `swipeFollowsTheCenterAndUsesPrebakedNeighbors` (afterwards individually 4 of 4, rare, open). **The assumption about light tracking (double baking) is wrong.** It was not the cause. |

### Film pipeline in the background (18.11.2026)

- **Finding:** After release and on the first switch to the front camera after an app update, the viewfinder stood still for 3–4 s (log: "Pipeline: 4051 ms"). The YCbCr sampler is immutable in the descriptor layout, so the film pipeline depends on the camera format. Front and rear cameras have different formats. Without a pipeline cache, the driver translated the large film shader in the draw thread under the viewfinder lock.
- **Solution:** A background thread creates the film pipeline of a new format (`FilmJob`, own shader module from `FilmPass::fragment_code`). The draw thread creates the pipeline layout beforehand. Until the pipeline is ready, the viewfinder draws the camera image without film. Prepasses such as halation are then omitted. Film changes do not wait for the job. A generation counter discards stale results, and the pipeline cache is warm afterwards. `clear_pipelines` and the destructor wait for the job. The code builds the pipeline with a blend constant (in the viewfinder 1, i.e. opaque). The cross-fade on film change then takes the same variant from the cache. Without a finished film pipeline, the app skips the cross-fade. At start the viewfinder stays black until the driver translates the film (at most `kStartupFilmNs` = 6 s).
- **Measurement (Pixel):** Pipeline 2067 ms in the background instead of a frozen viewfinder.
- **Black image after rebaking (18.11.2026):** The preview follows the light and rebakes the film every few seconds. Afterwards the driver translates the pipeline in the background (about one frame from the pipeline cache). During this time the viewfinder showed the camera image without film and without its own brightening (+4 … 5 EV in the dark). The image was practically black, on the front camera about every 3 s (documented in the log). Now `frame()` skips such frames and the previous image stays, at most `kFilmWaitNs` = 0.5 s. Afterwards the raw image comes as before, so that the viewfinder never freezes. Counter `stats_.film_skipped`. Checked on the Pixel: gone.
- **Open:** On the first film image of a new camera, a stutter of about 0.8 s remains. The code still creates the prepass pipelines (halation, adjacency effects, light sources) per format in the draw thread. They could move to the background in the same way.

## 13. Stutter after release and on rebaking (21.11.2026)

Branch `agent/sucher-ruckeln`. All numbers from the Pixel 11 Pro, log tags `nlg.viewfinder` and `nlg.develop`.

### Measurement before

| Situation | Finding |
|---|---|
| Normal operation, 30 fps | "Frames 5 s: 150, mean 33 ms, above 30 ms: 140–150" |
| Time per frame | CPU 1.5 ms, waiting for GPU 31–34 ms. GPU: metering grid 1.0 ms, prepasses 13.4 ms, film 16.8 ms |
| Quality level | fell in the first 5 s from L1 via L2 to L3. The GPU stayed at 31 ms |
| After every release (3 of 3) | about 2.3 s afterwards: 5–6 frames in a row with 140–270 ms (together about 0.7 s) |
| Camera meanwhile | "gap between camera images" 133–275 ms |
| End of the stutter | immediately before `nlg.develop` "dng: 2720×4080, RAW 1700 ms, baking 70 ms, film 1740–1990 ms", i.e. in the GPU phase film |
| Prepasses in the 5 s mean | rise from 13.4 to 18–19 ms |
| Rebaking without release | "Film change: 0.0 ms under lock (waiting for lock 30.9 ms)". Per rebake: one frame with 120–145 ms and two with about 75 ms |

### Causes

From the code:

1. **Development against viewfinder on the same GPU.** The development has its own `VkDevice` but shares the GPU.
   - Strips of 1.5 MP need about 0.15 s per GPU job.
   - Light sources and halation run for the whole image as one job.
   - The queue lock was global for all devices. `~OffscreenRenderer` called `vkDeviceWaitIdle` under it.
   - Up to 8 CPU workers ran at normal priority.
2. **Quality control.** It counted frames above 30 ms as slow. At 30 fps, 31–34 ms is normal because the GPU clock follows the load. Consequence: needless stepping down. Every level change from L2 on calls `setFixedSize` and rebuilds the swapchain with `vkDeviceWaitIdle`.
3. **Rebaking.** The next `frame()` created the intermediate images, shader modules, render passes and pipelines of the prepasses under the lock. The cross-fade draws up to 4 frames twice.
4. **Writing the DNG** (up to 12 × 25 MB) ran on the main thread.
5. **Statistics.** `stats()` from the main thread waited for the viewfinder lock. The raw statistics needed 20–70 ms on the camera thread.

### Implementation

The table quotes commit titles as in the Git history (German).

| Item | Commit title | Content |
|---|---|---|
| A | Sucher: Diagnose für Ruckler (Abstand zwischen Presents) | The app logs a line when the interval between two presents is > 50 ms, at most 4 lines/s: "Stutter: interval … ms (frame … ms, camera … ms), development RAW/merge/film GPU or no development, swapchain new, prepasses new, pipeline new, cross-fade, film waits for pipeline, image discarded, repeating request swapped ×n, camera images discarded n". ATrace sections `nlg.vf.frame`, `nlg.vf.fence`, `nlg.vf.extras`, `nlg.vf.swapchain`, `nlg.vf.prepare_film`, `nlg.vk.submit`, `nlg.dev.raw`, `nlg.dev.bokeh`, `nlg.dev.merge`, `nlg.dev.film`, `nlg.dng` (Kotlin). |
| B | Kamera: DNG-Schreiben nicht mehr auf dem Main-Thread | `withContext(Dispatchers.IO)` in `captureBurst`, `captureBracket`, `captureDng`. |
| D | Sucher: Qualitätsregelung zählt verspätete Bilder statt Frames über 30 ms | Late means: interval to the previous image > 1.5 camera intervals (counter `late_frames`). Down from 15 % over 1.5 s, up below 3 % over 10 s. No switch during a development and 3 s afterwards. A level change without swapchain rebuild does not exist yet. |
| C | Entwicklung: läuft der Sucher, bekommt er Vorrang | Signal "viewfinder active" (last image at most 250 ms old). When the viewfinder is active, strips have 0.5 instead of 1.5 MP. The result does not depend on the strip height (`test_develop` also checks 128 rows). Before every GPU job, wait at most 34 ms for the next viewfinder image. Pool threads run with nice 10, and two of them pause when the viewfinder is active (block division the same). The queue lock is per `VkDevice` instead of global, because Vulkan requires external synchronization only per device. Consequence: The development can take somewhat longer while the viewfinder is running (up to about one frame time per strip). |
| E | Sucher: Vorstufen eines neuen Films vor der Sperre anlegen | `set_film` calls `prepare` and `warm` (new in SceneOptics, Halation, Adjacency) outside the lock. `clear_pipelines` waits via its own lock and generation counter. |
| G | Sucher: Statistik ohne Warten auf den Frame, RAW-Statistik im Hintergrund | `stats()` reads from a copy with its own lock. `RawStatsCalc` runs on its own thread with background priority. The camera thread only copies rows. |
| HDR | HDR: Korrektur in der RAW-Statistik nicht mehr doppelt zurückgerechnet | `statsOf` already converted to the exposure without correction. `HdrPolicy.underEv` and `sceneRange` factored in `appliedEv` once more, and the underexposure went down to −3 EV. Now the statistics apply at the actual exposure. |

### To check on the device

Compare log lines before and after the change:

- "Stutter:" lines after release. Expected: intervals of at most about 80 ms instead of 140–270 ms, with cause "development film GPU".
- "Quality level …" must no longer appear in normal operation. The level stays L0.
- "Frames 5 s … above 30 ms" stays unchanged as a comparison.
- `nlg.develop` "Film … ms" may rise somewhat.
- After rebaking, no more frames above 100 ms. "Stutter" at most with "cross-fade".
- HDR correction with a window in the image stays steady instead of oscillating.
- Systrace with the sections from item A.

### Open

- Level change without swapchain rebuild: render smaller internally and scale, instead of `setFixedSize`.
- Light sources and halation for the whole image: since round 2 one partial job per render pass. Tiles would change the image (reach of the glow).
- One viewfinder image of 119–146 ms remains per photo (round 3). The cause is probably the upload of the whole image (`set_input`, one copy job of about 88 MB) or a single pass at full size. Clarify it with Systrace (`nlg.vk.submit`).
- Reuse `OffscreenRenderer` and `FilmPass` across photos (`FilmPass&` in the renderer, tables per photo).
- The cross-fade draws up to 4 frames twice.
- Item F is not implemented: To leave the raw target in the repeating request on release, a behavior change is necessary. While the app writes the series, the ring images hold almost all raw buffers. If the raw target stayed in the repeating request, the camera would wait for free raw buffers. The whole stream including the viewfinder would then stand still (that is what `stopRaw` is for). In addition there is the frame rate change bright/dark, which also restarts the request.
- `sceneRange`: The code handles the 0.1 % quantile at the histogram floor (see docs/16 §4.2, `LOW_FLOOR`). Observe on the Pixel
  whether the choice stays steady in scenes that are barely exposed.

### Round 2 (measurement on the Pixel with round 1)

| Finding | Change (commit) |
|---|---|
| Normal operation at L1: 40 ms per frame at a camera interval of 33.3 ms, 27.6 fps. No image above 1.5 intervals, and the level never fell | `PaceMeter`: per window of 1 s, it compares the mean viewfinder interval with the camera interval. Above 1.08, every image counts as late. Stepping up learns. If the level falls again within 20 s, the waiting time doubles (10 to 160 s) ("Sucher: Qualitätsregelung stuft auch bei zu langsamem Takt herunter") |
| One viewfinder image of 203–249 ms per photo at the start of the film phase | While the viewfinder runs, light sources and halation of the whole image use one submit per render pass (`end_pass` with `PassSplit`). Commands and order stay the same ("Entwicklung: Leuchten und Halation des ganzen Bilds in Teilaufträgen") |
| Film phase 70–83 ms per viewfinder image. Raw phase 51–65 ms, prepasses 31–37 ms GPU (raw stage without GPU: shared bandwidth and power) | During a development the viewfinder recalculates the prepasses only every third image. Strips have 0.25 MP ("Sucher: während der Entwicklung leichter, Streifen 0,25 MP") |

### Round 3 (measurement on the Pixel with round 2)

| Finding | Change (commit) |
|---|---|
| Normal operation 37–38 ms per frame (27–29 fps), no "quality level" line. Camera intervals 33/67/100 ms with "camera images discarded 0". The camera itself skipped sensor images, and the mean of the intervals was equal to the viewfinder interval | Camera interval = 25 % quantile of the intervals of the sensor timestamps in the window ("Sucher: Kamera-Intervall aus dem kleinsten regelmäßigen Abstand, Wärmeschwelle 0,95") |
| Emulator: 18–24 ms per frame, nevertheless L1 → L2 → L3 in 2 s each. Trigger: thermal forecast 0.90 (threshold 0.85), not the cycle | The forecast alone steps down only from 0.95 (same commit) |
| After release no more frames ≥ 150 ms, viewfinder 28.7–30.1 fps, but film phase 3.9–4.9 s (45 strips, about 68 ms per job = two viewfinder intervals) | Before a strip, wait only if the viewfinder had no image since the last one. Strips have 0.3 MP. Estimate: 37 × about 36 ms ≈ 1.3 s, plus light sources/halation about 0.35 s, plus upload/encode about 0.6 s. The sum is ≈ 2.3 s ("Entwicklung: nur auf den Sucher warten, wenn er seit dem letzten Streifen kein Bild hatte") |

To be expected on the Pixel (round 3):

- Normal operation at 37–40 ms per frame: after about 2–2.5 s "quality level L…", then 30 fps. Stepping up at the earliest after 10 s, on failure after 20, 40 … s.
- In low light (15 fps) no stepping down just because of the frame rate.
- Film phase (`nlg.develop` "Film … ms") about 2.3–3.0 s, viewfinder in the film phase at least 22 fps (target about 28).

### Round 4 (emulator, 21.11.2026)

| Finding | Change (commit) |
|---|---|
| The emulator stepped to L1 at about 21 ms per frame ("Frame 20.9 ms, late 100 %"). Cause 1: When the app swapped the repeating request (idle frame rate 30 → 15 fps), the camera still delivered about 5 × 33.3 ms, then 66.7 ms. The window over the switch had 33.3 ms as quantile and the viewfinder 54.7 ms. So the 66.7 ms intervals counted as late. Cause 2: At an even 15 fps the viewfinder interval of 72.1 ms was just above 1.08 × 66.7 ms (sensor intervals 66.7 ms with single 80/98 ms, arrival 22–144 ms) | `PaceMeter` knows the counter of repeating requests. After a swap, it takes no intervals for 0.5 s and discards interval and verdict. It counts no image as late until the end of the next window. In addition, the viewfinder counts as a bottleneck only if it spends on average at least 0.8 camera intervals in `frame()` in the window (Pixel 33–40 ms at 33.3 ms). `late()` bundles the decision ("Sucher: Qualitätsregelung ohne Urteil nach Bildratenwechsel und bei geringer Auslastung") |
| The ADPF session captured the thread `nlg-preview` of the first camera. Every `ViewfinderCamera` starts its own threads and ends them in `close()` (camera switch, pause/resume). `hintsTried` was never reset, so the session afterwards pointed to an ended thread | `HintThreads` remembers the thread. `startHints` closes an old session and creates a new one, and `stopHints()` runs in `stopCamera`. This applies only to the camera that still runs (`setThreads` only from API 34, minSdk 29) ("Sucher: ADPF-Sitzung je Kamera neu anlegen") |

Emulator afterwards: 60 s runtime, 30 → 15 fps, no "quality level" line ("Frames 5 s: 151, mean 19.4 ms … 29.8 fps", then "75, mean 21.0 ms … 15.0 fps"). After two camera switches, `dumpsys performance_hint` shows exactly one session of the app with the TID of the current `nlg-preview`.

To check on the Pixel (round 4):

- Normal operation at 37–40 ms per frame still steps down in about 2–15 s and then holds 30 fps.
- After idle frame rate 30 → 15 fps and back, no "quality level" line.
- After a camera switch, `adb shell dumpsys performance_hint` shows one session with the TID of the current `nlg-preview` (`ps -T`).

Open (both existed before round 4, not part of it):

- Warning "sending message to a Handler on a dead thread" from `ViewfinderCamera.kt:75` (`onClosed` after `quitSafely`).
- "light follow failed … JobCancellationException" on camera switch.

### Round 5 (code analysis, 21.11.2026)

| Finding | Change (commit) |
|---|---|
| Per photo, exactly one viewfinder image of 104–117 ms remains (otherwise 30–31 ms), "at the start of the film phase" (round 2). The upload of the scene (`set_input`: creating the images and the pipeline at full size, then a single copy job of about 89 MB, 2720×4080 fp16 RGBA) ran in no phase. The log line named a stutter in this time "no development". The cause is not documented | New phase `kUpload` (`activity.h`, ATrace `nlg.dev.upload`). The code counts jobs per thread (`vk::JobStats`). `OffscreenRenderer::setup_ms()` and a new log line under `nlg.develop`. This is pure diagnostics. Image and sequence do not change ("Sucher: Diagnose für Ruckler beim Hochladen (Phase, GPU-Aufträge)") |

Hypotheses (code analysis, unmeasured):

- **H1 (most likely): copy job.** `upload_image_fill` copies the whole image with one `vkCmdCopyBufferToImage` into the optimal layout, in one submit, with no `yield_to_viewfinder` before. If the job occupies the GPU for about 70–85 ms, the viewfinder waits that long for its fence. This fits: exactly once per photo, at the start of the film phase, and it is the only remaining unshared job at full size. Recognizable by: "longest job … ms upload" at about 70–110 ms, "creating" small. Fix: copy in bands (about 0.3 MP like the strips) as separate submits with `yield_to_viewfinder` in between. The result stays bit-identical.
- **H2: allocating the device memory.** The kernel driver allocates about 450 MB (input, readback buffer, staging, `s0`/`s1`/`tmp` of the scene optics). It could hold a driver-wide lock and block submit and fence of the viewfinder. Recognizable by: "creating … ms" in the order of magnitude of the stutter, "longest job" small.
- **H3: a single pass at full size in light sources/halation** (scene light pass, bloom copy, accumulation or blur at full size with σ ≤ 12 px). Each is a job despite `PassSplit`. Recognizable by: film "longest … (light sources/halation)" above 70 ms. Fix (if confirmed): split the pass into bands.

Addition: The development uses no queue priority (`VK_EXT_global_priority` / `VK_KHR_global_priority`). Low priority for the development would be a later option. It works only if the driver can preempt. With H2 it does not help.

Log line under `nlg.develop` after the film pass: "GPU jobs: upload X ms (creating Y ms, longest job Z ms upload), film N jobs (over 50 ms: M), together S ms, longest L ms (label)". The line measures the waiting for the fence in `OneShot::submit_and_wait`.

To check on the Pixel (round 5):

- Release a few photos and log with `adb logcat -s nlg.viewfinder nlg.develop` meanwhile. Afterwards close the app (`force-stop`, AGENTS.md).
- Stutter line of the viewfinder (104–117 ms): "development upload" means a stutter in the upload (H1 or H2). "film GPU" means a stutter in the film pass (H3). "no development" still means a stutter outside both (discard hypotheses, use Systrace). The phases stay until the next image. If the upload ends in the long frame, both names appear.
- Line "GPU jobs": H1: longest upload job ≈ stutter minus one viewfinder image, "creating" small. H2: "creating" large, job short. H3: film job "light sources/halation" above 70 ms. If no number is large, the cause is elsewhere (driver, memory pressure).
- Optionally Perfetto: overlay `nlg.dev.upload`, `nlg.vk.submit` and `nlg.vf.fence`. With H1/H3, the long fence of the viewfinder coincides with a long `nlg.vk.submit` of the development.

Emulator times are not representative (host GPU via gfxstream). Only values from the Pixel are reliable.

### Round 5: measurement on the Pixel (22.11.2026)

4 photos with the rear camera, Warm 400 (2720×4080), pauses 12 s, plus 2 photos with the front camera.

| Quantity | Rear camera (4 photos) | Front camera (2 photos) |
|---|---|---|
| GPU jobs upload | 116–167 ms | – |
| of which creating | 79–103 ms | – |
| longest copy job | 3.7–27 ms | – |
| longest film job | 101–131 ms ("light sources/halation") | 65 / 84 ms |
| longest viewfinder frame per photo | 105–159 ms, phase always "development film GPU" | none above 76 ms |
| Stutter lines in the phase "upload" | at most 78 ms | – |

Classification of the hypotheses:

- **H1 refuted:** The copy job is short (at most 27 ms).
- **H2 not decisive:** The creating takes 79–143 ms without a viewfinder frame hanging.
- **H3 confirmed:** The long viewfinder frame falls into the film phase. The longest film job is "light sources/halation".

Caveat: The device was probably not lying still in these series (note from the user). The values are comparable only
with reservations (see round 6).

### Round 6 (Pixel, 22.11.2026)

| Finding | Change (commit) |
|---|---|
| Labels per render pass in `vk::JobStats` (`end_pass` with label) show the culprit job: "Halation: source" with 117–181 ms. For every small pixel, the halation source computes f × f exposures of the whole image (11 MP) in one draw. Perfetto (atrace gfx, sections `nlg.vf.fence` and `nlg.vk.submit`): The longest fences of the viewfinder (220 and 232 ms) each overlap a single submit of 172 and 182 ms | Diagnostics: `end_pass` takes a label. Every render pass of scene optics and halation carries its own ("Optics: scene light", "Optics: horizontal full" …, "Halation: source/horizontal/vertical"). The log line "GPU jobs" thus names the pass ("Entwicklung: Quelle der Halation in Bändern, Aufträge je Pass benannt") |
| The halation source is a single job of 117–181 ms | If the viewfinder is running (divider set), the source draws in row bands of about 1.5 MP of the whole image. Each band is its own job, with priority for the viewfinder in between (`end_pass`). Render area and scissor are per band, and the viewport covers the whole target. Bands after the first use a render pass with LOAD (the previous one has UNDEFINED as initial layout). Without viewfinder there is one band as before. Bit-identical: `develop_memory_12mp` (12 MP, Warm 400, with a dummy viewfinder against without) is green on the Pixel ("Entwicklung: Quelle der Halation in Bändern, Aufträge je Pass benannt") |

`develop_matches_lab` misses the parity (mean 0.23–0.35, threshold 0.3), also without the change and with the same numbers. This is pre-existing and not part of this round.

Before/after, 5 photos each with the rear camera, Warm 400, pauses 12 s. The device got warmer in both series. Photo 3 or 5 was in landscape:

| Quantity (photo 1 / 2 / 3 / 4 / 5) | Before | After |
|---|---|---|
| longest film job | 116.8 / 125.6 / 178.9 / 171.4 / 181.2 ms (all "Halation: source") | 52.1 / 48.2 / 66.1 / 75.8 / 97.8 ms (all "strips") |
| longest viewfinder frame (without frames directly after a rebake) | 112 / 158 / 180 / 221 / 234 ms | 92 / 106 / 117 / 145 / 144 ms |
| Frames ≥ 100 ms | 1 / 1 / 6 / 14 / 16 | 0 / 2 / 9 / 10 / 13 |
| Film phase | 4095 / 4105 / 4393 / 5135 / 5727 ms | 4404 / 4321 / 4863 / 5254 / 5603 ms |
| Film jobs | 68 | 76 |

Caveat: The device may not have been lying still in these series (note from the user). Movement triggers rebaking and
exposure jumps. The evaluation excludes frames directly after a rebake, but the values are nevertheless comparable only with
reservations. This also applies to the measurement of round 5.

Perfetto, one film phase each:

| Quantity | Before | After |
|---|---|---|
| longest fences | 220 / 132 / 130 ms or 232 / 148 / 146 ms | 142 / 136 / 128 ms |
| longest submit | 172 / 182 ms | 98 ms |
| median of the submits | 45 / 51 ms | 42 ms |

Result: The peak of 160–235 ms per photo is gone. Frames of 100–145 ms remain as soon as the device is warm. Then the strips (0.3 MP) take 50–98 ms instead of about 36 ms (round 3), and a viewfinder image waits behind a strip. The 8 additional jobs make the film phase about 0.1–0.3 s longer. In the cool measurement it is 4.3–4.4 instead of 4.1 s, and with a warm device the same.

Rebaking: Each rebake (light of the camera, about every 2–3 s, also with "prebaked true") produces two long frames: cool 86 + 72 ms, warm up to 155 + 121 ms. This also happens without development (10:11:36: 155 ms). Not yet fixed.

Open (round 6):

- Adapt the strip size to the measured job duration (goal: at most one viewfinder interval).
- Stutter on rebaking.
- `develop_matches_lab` parity (pre-existing).

### Round 7 (Pixel, 22.11.2026): strip size by GPU time

| Finding | Change (commit) |
|---|---|
| With a warm device, strips of 0.3 MP take up to 63 ms (waiting for the fence). The scene is 4080 pixels wide (sensor orientation), and 0.3 MP is 73 rows. The margin of the adjacency effects has 27 rows, so the target is 127 rows high | see below |
| First attempt (not adopted): control by waiting for the fence. The waiting includes the viewfinder work queued before it: 32 and 73 rows both wait ≈ 32 ms at the median. The control therefore ran to the lower limit of 32 rows. The film phase grew from 4.1 to 6.3–7.8 s (series N1, longest viewfinder frame 84 / 78 / 76 / 91 / 102 ms, frames ≥ 70 ms 6 / 9 / 10 / 27 / 34) | discarded |
| Waiting for the fence also measures the load of the viewfinder | `OneShot` measures the GPU time per job with timestamps (`last_job_gpu_ms`, TOP_OF_PIPE to BOTTOM_OF_PIPE). Film strips: The height for the next photo follows the median of the GPU time per pixel of the target (moving 0.6 new / 0.4 old). The target is 22 ms, and the range is 32 rows up to 0.3 MP. The first photo after the start takes 0.3 MP. Halation bands follow the same rule within the photo (start 1.5 MP, 0.2–3 MP). The log line "GPU jobs" additionally shows strips, rows, margin, GPU median and longest strip. Bit-identical: `develop_memory_12mp` is green (second photo with dummy viewfinder with adapted size: 40 → 56 strips, same image). Also green: `film_shader_matches_lab_preview`, `pack_bake_darkroom_matches_lab`, `darkroom_proxy_matches_lab`, `darkroom_crops_like_output`, `activity_upload_phase_is_named`, `vulkan_engine_create_and_selftest` ("Entwicklung: Streifen- und Bandgröße nach gemessener GPU-Zeit") |

Measurement conditions: The device lay still, and the camera looked at a calm scene (confirmed by the user). 5 photos each with the
rear camera, Warm 400, pauses 12 s, without Perfetto. The `thermalservice` delivers only frozen values (soc/skin
unchanged), therefore the battery temperature from `dumpsys battery`: Before 35.8 → 38.1 °C, after 35.9 → 38.4 °C. In
both series there was no rebake and no auto_ev jumps in the film phase (one rebake frame of 67 ms in
before, photo 2, is excluded). We discarded a first before series of this round (before the confirmation, photo 2 in landscape),
because the device may have been moved.

| Quantity (photo 1 / 2 / 3 / 4 / 5) | Before (ed875b20) | After |
|---|---|---|
| longest viewfinder frame in the development | 71 / 69 / 81 / 91 / 101 ms | 70 / 63 / 68 / 78 / 90 ms |
| Frames ≥ 70 ms | 1 / 0 / 3 / 10 / 19 | 0 / 0 / 0 / 4 / 16 |
| Frames ≥ 100 ms | 0 / 0 / 0 / 0 / 2 | 0 / 0 / 0 / 0 / 0 |
| longest film job (fence) | 43.6 / 48.1 / 46.0 / 46.6 / 62.9 ms | 46.4 / 41.9 / 42.0 / 47.2 / 52.3 ms |
| Strips (count × rows) | – | 42×73 / 73×42 / 77×40 / 96×32 / 96×32 |
| GPU median per strip | – | 28.8 / 22.6 / 26.9 / 28.5 / 33.8 ms |
| longest strip (GPU) | – | 46.0 / 41.2 / 41.1 / 47.1 / 53.4 ms |
| Film phase | 4062 / 3666 / 3891 / 4018 / 4582 ms | 4083 / 4562 / 4649 / 6026 / 6358 ms |

Result: Frames ≥ 70 ms 33 → 20 (sum over 5 photos), longest frame 101 → 90 ms, no more frames ≥ 100 ms.

Price: The film phase becomes longer in total (20.2 → 25.7 s, +27 %), with a warm device by 1.4–2.0 s per photo. The goal
"no strip above about 33 ms" is not reached with a warm device. At the lower limit (32 rows) the target is still
86 rows high (margin 2 × 27). So the GPU time falls only to about 34 ms at the median, and the longest strip to 53 ms.
Smaller strips are not worthwhile because of the margin.

#### Middle course (lower limit twice the margin)

| Finding | Change (commit) |
|---|---|
| At target 22 ms the median would already be above it with a cool device (0.3 MP ≈ 29 ms GPU). The height would practically always sit at the lower limit | Lower limit max(32, 2 × margin) = 54 rows (margin 27), target median 22 → 28 ms. Cool, the height stays at 73 rows (0.3 MP). Warm, it gets smaller (down to 54). Halation bands keep their limits (0.2–3 MP, target 22 ms). Their longest job was in no series the longest film job (always strips). At 11–16 ns per pixel, 22 ms gives 1.4–2 MP per band, i.e. in the middle of the range. `develop_memory_12mp` is bit-identical and green on the Pixel (the adapted second pass stayed cool at 40 strips). The same test checks the independence from the strip height with 64 and 750 rows ("Entwicklung: Streifen mindestens zweimal der Rand, Ziel 28 ms") |

Measurement under the same conditions (calm, 5 photos, Warm 400, 12 s, without Perfetto). Before this, the device had cooled down
(battery 33.5 °C). We brought it to 35.8 °C with the viewfinder running (161 s), then released. End: 37.9 °C. No
rebakes and no auto_ev jumps in the film phases.

| Quantity (photo 1 / 2 / 3 / 4 / 5) | Before (ed875b20) | After (0d6cc0dc, lower limit 32, target 22) | Middle course |
|---|---|---|---|
| longest viewfinder frame in the development | 71 / 69 / 81 / 91 / 101 ms | 70 / 63 / 68 / 78 / 90 ms | 69 / 74 / 69 / 73 / 78 ms |
| Frames ≥ 70 ms | 1 / 0 / 3 / 10 / 19 | 0 / 0 / 0 / 4 / 16 | 0 / 4 / 0 / 5 / 4 |
| Frames ≥ 100 ms | 0 / 0 / 0 / 0 / 2 | 0 / 0 / 0 / 0 / 0 | 0 / 0 / 0 / 0 / 0 |
| longest film job (fence) | 43.6 / 48.1 / 46.0 / 46.6 / 62.9 ms | 46.4 / 41.9 / 42.0 / 47.2 / 52.3 ms | 43.1 / 43.2 / 43.0 / 48.4 / 49.0 ms |
| Strips (count × rows) | – | 42×73 / 73×42 / 77×40 / 96×32 / 96×32 | 42×73 / 50×62 / 53×58 / 50×61 / 56×55 |
| GPU median per strip | – | 28.8 / 22.6 / 26.9 / 28.5 / 33.8 ms | 30.6 / 29.7 / 26.4 / 30.3 / 31.8 ms |
| longest strip (GPU) | – | 46.0 / 41.2 / 41.1 / 47.1 / 53.4 ms | 41.5 / 42.9 / 43.1 / 48.1 / 50.1 ms |
| Film phase | 4062 / 3666 / 3891 / 4018 / 4582 ms | 4083 / 4562 / 4649 / 6026 / 6358 ms | 4123 / 4067 / 3926 / 4128 / 4556 ms |

Result: The middle course is better in this series than both variants. Longest frame: 78 ms (before 101, after 90).
Frames ≥ 70 ms: 13 (33 / 20). Film phase: 20.8 s, i.e. +3 % compared with before (after +27 %).

Caveat: one series each. The warm-up ran via the viewfinder instead of preceding work. We did not measure the scatter between
series. The goal "no strip above 33 ms" applies to the median. The longest strip is still
at 41–50 ms GPU time.

Open (round 7):

- Scatter over several series (the middle course decides the trade-off between film phase and viewfinder).
- Stutter on rebaking (still open).
- `develop_matches_lab` parity (pre-existing).

### Round 8 (Pixel, 22.11.2026): switch "HQ-Vorschau im Sucher"

| Finding | Change (commit) |
|---|---|
| The prepasses of the viewfinder (lateral chromatic aberration, halation, adjacency effects, bloom, light-source blocks) cost about two thirds of the GPU time per frame in normal operation. They also drive the frames up during the development | Setting "HQ-Vorschau im Sucher" (HQ preview in the viewfinder) in simple mode (camera view), default on (addendum 22.11.2026: default off). Off: the viewfinder shows no lateral chromatic aberration, halation, adjacency effects, bloom and light-source blocks. Film tables and grain stay, and the photo stays unchanged. Off takes precedence over "Live-Vorschau" and quality control. The surface continues to follow the level (details docs/07 §9, docs/09 §4.1). Unit tests Settings and PreviewEffects are green. `viewfinder_without_hq_skips_extras_and_ca` is green on the Pixel (with HQ 3 prepasses, without 0. Lateral chromatic aberration is visible with HQ. Without HQ the image is bit-identical to the image without it). In addition, `film_shader_tiles_equal_whole` and `film_shader_matches_lab_preview` are green ("Sucher: Schalter „HQ-Vorschau im Sucher“", 2c675b78) |

Measurement conditions: The device lay still, and the camera looked at a calm scene (confirmed by the user). Rear camera, Warm 400,
2720×4080, 5 photos each, 12 s pause, without Perfetto. Three series in a row: HQ on (A1), HQ off (B), HQ on (A2). We
flipped the switch via the settings page. The engine reported "HQ preview off" immediately, without restart. After
restarting the app, "off" stayed (prepasses 0.0 ms). Battery temperature (`dumpsys battery`): A1 22.4 → 27.4 °C,
B 29.1 → 29.1 °C, A2 30.2 → 33.6 °C. B thus ran warmer than A1. In no series was there a rebake.

Evaluation: We took the frames from the "Stutter" lines (interval > 50 ms, at most 4 lines/s, so the counts are
lower bounds). We counted from release to the end of the development. We excluded gaps where the camera itself
left ≥ 100 ms between two images (the release itself).

Normal operation (mean per frame):

| State | A1 (HQ on) | B (HQ off) | A2 (HQ on) |
|---|---|---|---|
| before the first photo, 15 fps | 50–51 ms (GPU prepasses 34, film 12 ms) | 14.7 ms (prepasses 0.1, film 11.2 ms) | 39–50 ms (prepasses 26–32, film 12.5–13.4 ms) |
| 30 fps after release (5 s window including development) | 30.5–39.7 ms | 11.7–14.6 ms | 29.7–41.3 ms |

Quality level: A1 fell to L1 after the series ("Frame 40.1 ms, late 100 %"). A2 rose again to L0. B stayed at L0
the whole time (no "quality level" line).

| Quantity (photo 1 / 2 / 3 / 4 / 5) | A1 (HQ on) | B (HQ off) | A2 (HQ on) |
|---|---|---|---|
| longest viewfinder frame in the development | 85 / 86 / 79 / 90 / 83 ms | 65 / 69 / 60 / 68 / 56 ms | 91 / 92 / 87 / 89 / 84 ms |
| Frames ≥ 70 ms | 12 / 10 / 11 / 14 / 8 (55) | 0 / 0 / 0 / 0 / 0 (0) | 7 / 13 / 6 / 8 / 14 (48) |
| Frames ≥ 100 ms | 0 | 0 | 0 |
| Film phase | 4190 / 4050 / 4077 / 3944 / 3964 ms | 3831 / 3410 / 3434 / 3409 / 3666 ms | 3684 / 3865 / 3974 / 3896 / 3944 ms |
| longest film job of the development | 39.7–49.8 ms | 35.8–47.8 ms | 42.6–47.5 ms |

The longest film job is a strip or "Halation: source". The development always calculates fully.

Unchanged in all series: At release itself there are 1–2 gaps of 141–206 ms. In these gaps the camera delivered no images
for 143–276 ms (capture, "no development" or "merge"). Directly afterwards comes a frame of 98–116 ms. This does not
depend on the switch.

Viewfinder screenshots in both positions: With HQ there are slight halos around the bright balls and somewhat softer, warmer
highlights. Without HQ the edges are somewhat harder. The film look (colors, contrast) is recognizable equally in both.

Test photos. A1: NLG_20261122_114051_731, _114103_858, _114115_973, _114128_091, _114140_221. B: NLG_20261122_114349_510,
_114401_635, _114413_763, _114425_883, _114438_026. A2: NLG_20261122_114556_371, _114608_510, _114620_643, _114632_757,
_114644_879.

Result: With HQ off, the viewfinder costs about one third of the GPU time (the prepasses drop out entirely). In the development
there is no frame ≥ 70 ms (with HQ about 50 per 5 photos). The longest frame is at 69 instead of 92 ms. The film phase
is on average about 0.4 s shorter (B 3.55 s, A1 4.04 s, A2 3.87 s), although B ran warmer than A1.

Caveat: one series each. The temperature was not the same.

Open (round 8):

- Gap at release itself (camera, independent of HQ).
- Rebaking did not occur in this round and is therefore not measured.
- `develop_matches_lab` parity (pre-existing).
- ~~The control steps down over L1 with HQ off, although L1 then saves nothing anymore (it costs 1.5 s to L2). This did not
  occur in the measurement.~~ Done. Addendum 22.11.2026: default off, the control skips L1 with HQ off.

### Round 9 (emulator, 02.12.2026): bokeh, development thread, strips always

| Finding | Change (commit) |
|---|---|
| The GPU bokeh ran as one job per layer (≈ 6 s on the emulator) and was counted as "RAW" in the stutter lines, so stutters were blamed on the wrong phase | New activity phase `kBokeh` (stutter line "bokeh"). Bokeh on the GPU while the viewfinder is active: short dispatches are batched into one job up to `kBandTargetMs` (20 ms), longer dispatches are split into bands of workgroup rows, each band its own job with `yield_to_viewfinder` before it. The band height follows the measured GPU time per workgroup, normalized by kernel area (conv) or Gauss strip width. The band offset reaches the shaders as push constant `gy` (`wg_y()`/`gid_y()` in `bokeh_common.glsl`). A first attempt with `vkCmdDispatchBase` was dropped (`bokeh_matches_lab` failed on the emulator; the cause was a dangling-else bug, but the push constant is portable and stays). Without viewfinder: one job per layer as before. Test `bokeh_gpu_bands_with_viewfinder_equal_whole` (bit-identical) |
| The development thread (app thread, normal priority) works along in `parallel_rows` and runs the single-threaded parts, so it competes with the viewfinder and UI threads | `ScopedLowPriority` (nice 10) in `nlg_develop`, `nlg_merge_dngs`, `nlg_merge_bracket_dngs`; threads started inside inherit it |
| The JPEG XL encoder started more threads than the other stages | Threads limited to `worker_count()`, minus 2 while the viewfinder runs |
| If the viewfinder was not active at the start of the photo (gallery or leftovers develop, then the camera opens), the film pass used large strips and no partial jobs | The film pass always uses the viewfinder strip height and always splits light sources/halation into partial jobs (`PassSplit`). `kTilePixels` removed. `develop_memory_12mp` ("with viewfinder: 40 strips"), `film_shader_tiles_equal_whole` green |
| A photo with viewfinder bokeh and no depth map was developed twice (develop, estimate depth from the JPEG, develop again with bokeh) | `DevelopService.develop()` first estimates the depth from the darkroom proxy (`depthImage`, long side 1024, look of the recipe, film pass at small size) and then develops once. The estimate runs with background thread priority |

Measurement (Android emulator Medium_Phone_API_37, Pro mode switched on only in a temporary local build, because
`UiMode.SWITCH_VISIBLE` is false in the repo): per photo "depth … in 1.2–1.5 s", then one development (before: two).
Bokeh time inside "RAW": one job per dispatch 5.8–6.0 s, after batching 1.54–1.60 s (before the change, unsplit, also
about 6.0 s). Viewfinder during the series: 30 fps, longest frame 12.9 ms, no stutter line with phase bokeh/film. A JPEG XL
photo developed without error. Engine tests green: `bokeh_gpu_bands_with_viewfinder_equal_whole`, `bokeh_matches_lab`,
`develop_memory_12mp`, `film_shader_tiles_equal_whole`, `frame_diag_*`, `parallel_rows_*`, `develop_matches_lab`,
`darkroom_crops_like_output`, `activity_upload_phase_is_named`, merge tests; unit tests core:media green.

Caveat: only the emulator was measured (timings not representative, see above). The Pixel was not available. The
viewfinder bokeh is currently not reachable for users (switch hidden).

To check on the Pixel:

- Longest viewfinder frame and frames ≥ 70 ms during development with viewfinder bokeh (stutter lines "bokeh", "film").
- Bokeh duration with the viewfinder active compared with the unbanded time.
- Effect of nice 10 on the development duration and on the frame rate.
- Depth estimate from the proxy: time per photo and agreement with the estimate from the JPEG.

Open (round 9):

- Measurement on the Pixel.
- The band target of 20 ms (`kBandTargetMs`) is not measured on the Pixel.
- With JPEG XL and "save depth", the depth estimate after the development still renders the full DNG via
  `renderDeveloped` (the JXL file has no platform decoder): a second full film pass per photo. Not changed.
