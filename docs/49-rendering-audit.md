# 49 – Rendering Audit: Quality and Speed (Task List)

Status: 10.12.2026. Audit of the whole render path at commit `0032c1b`. This document changes no code. It is the
task list for the agents that implement the fixes.

## 1. What this repo does, and the load assumed

NLG is an Android camera app. It develops raw sensor data through a physical film and lens model. A native
C++/Vulkan engine renders the live viewfinder and the final photo. A Python model (`lab/`) is the reference: the
engine must match it within ΔE2000 limits (docs/12 §6).

Load assumed: one user, one phone. Reference device Pixel 11 Pro; also mid-range Mali and Adreno GPUs; emulator
with MoltenVK for tests. The viewfinder runs at 30 fps for minutes (heat, battery). Photos are raw bursts of
12 to 50 MP, developed on the device with tight memory.

## 2. How the audit was made, and how far to trust it

- Seven auditors read one area each (sections 6 ff.). Each finding names a concrete case and a fix.
- Nothing was built, run or measured. Every speed finding is a count from the code (passes, fetches, bytes). Its
  confidence is `needs measurement`: measure before and after, and drop the change if the gain is in the noise.
- `verified` means the auditor traced the code path. `likely` names what is unproven; prove it first.
- Spot checks by the lead auditor against the code confirmed: RAW-01 (`merge.cpp` L426-L427 tile grid, L576
  fallback), RAW-02 (`raw.cpp` L1194 `neutral / nmax`), RAW-05 (`denoise.cpp` L373 exact algebraic inverse),
  VF-01 engine side (window size is read only in `create_swapchain`), KT-01 (`DarkroomSession.close()` is
  `@Synchronized` on the session, not on `developer`), KT-03 (no `EDGE_MODE` or `NOISE_REDUCTION_MODE` anywhere in
  `core/camera`). The other findings were not re-checked by a second reader.
- Each area lists `Read` and `Not read`. Section 5 sums up what nobody read.

119 findings: 4 must, 60 should, 55 nice. By kind: 39 speed, 22 quality, 21 bug, 19 missing test, 11 memory, 7 lean.

## 3. Rules for the implementing agents

1. Read `AGENTS.md` first. One finding = one commit. Commit locally, do not push.
2. Do phase 0 first. Without TST-01, TST-02 and TST-03 nobody can prove "pixels unchanged" or "faster".
3. Before you fix a `likely` finding, reproduce it (the `Verify` line says how). If it does not reproduce, mark it
   closed in the table with one line of reason. Do not fix what you could not show.
4. Before you fix a speed finding, measure with the harness from TST-02. Keep the change only if the gain is
   clear and the output hash (or the parity test) is unchanged. Write both numbers into the commit message.
5. A change to the film model goes into lab and engine in the same commit; parity tests must be green. A change
   in `modules/` or the generator needs `cd lab && .venv/bin/python tools/gen_modules.py --check`.
6. Run tests on the emulator, only the affected ones (`bash engine/run_tests.sh <filter>`). Never
   `connectedAndroidTest`. The Pixel only when the user asks; measurements that need the Pixel are listed per
   finding, collect them and ask the user.
7. Two agents never edit the same file at the same time. Conflict groups are in section 4.3.
8. The features removed for patent reasons (see AGENTS.md) stay removed. No third-party code
   or data.
9. Tick the `Done` box in section 4.4 when the finding is fixed and verified, or write `closed: <reason>`.

## 4. Plan

### 4.1 Phases

**Phase 0 – Safety net (blocks everything else)**

| Step | Findings | Result |
|---|---|---|
| 0.1 | TST-03, TST-05, TST-14 | A green run means the tests ran. Skips are counted; strict mode fails on a skip. |
| 0.2 | TST-01 | Goldens have a provenance; re-recording leaves a trace. |
| 0.3 | TST-02, TST-15 | `bench_*` cases in `nlg_engine_tests`: time, peak memory, output hash; compare script. |
| 0.4 | TST-04, TST-10, TST-12 | Parity also sees local errors, negative and non-finite pixels. |
| 0.5 | TST-11, TST-13 | Filtered test runs are cheap enough to run after every step. |

**Phase 1 – Wrong pixels and crashes (correctness)**

| Order | Findings | Note |
|---|---|---|
| 1.1 | VF-01, VF-03 | Check VF-01 on the emulator first (one minute). Same code place. |
| 1.2 | KT-01, KT-07, KT-13 | Lifetime and locking across JNI. |
| 1.3 | VF-02, VF-11, VF-10 | Device lost, GPU hang, stale depth. |
| 1.4 | FILM-06 (+ test from FILM-16), FILM-05, FILM-07, FILM-08, FILM-09, FILM-11, MOD-15 | Guards and pack checks. |
| 1.5 | MOD-05, VF-09, RAW-04, DEV-13 | Wrong result in a defined case. |

**Phase 2 – Image quality (film model changes: lab and engine together)**

| Order | Findings | Note |
|---|---|---|
| 2.1 | RAW-01, RAW-02, RAW-03, RAW-05 | Merge borders, highlights, denoise bias. Biggest visible gain in night photos. Check RAW-02 and RAW-03 against docs/16 first. |
| 2.2 | DEV-01, DEV-02 | One film scale for grain, halation, adjacency, bloom, and for the darkroom preview. |
| 2.3 | KT-02, KT-03, KT-14, VF-14, VF-15, DEV-10 | Viewfinder closer to the photo. |
| 2.4 | MOD-01, MOD-06, MOD-07, RAW-06, RAW-16, DEV-03, DEV-11 | Sampling and resampling quality. |
| 2.5 | VF-05, VF-07, KT-09 | Depth image, HQ viewfinder during development, viewer zoom. |

**Phase 3 – Viewfinder speed and battery (measure each on the Pixel; ask the user)**

| Order | Findings | Note |
|---|---|---|
| 3.1 | VF-06, KT-10 | Display rate and ADPF target: likely the largest battery items, no pixel change. |
| 3.2 | VF-04 (before VF-05), VF-12, VF-13 | Work per frame that is not needed. |
| 3.3 | FILM-02, MOD-08, FILM-12, MOD-11, MOD-12 | Fetches and uniform-only maths in the merged pass. |
| 3.4 | MOD-04, MOD-10, MOD-14, FILM-13 | Module cost in the viewfinder. |
| 3.5 | VF-08, FILM-10, FILM-14, KT-06, KT-11, KT-12 | Hitches: bokeh rebuild, bake, film change, camera close. |

**Phase 4 – Development speed and memory**

| Order | Findings | Note |
|---|---|---|
| 4.1 | FILM-01 + DEV-04, DEV-05, MOD-02, RAW-07, DEV-08, DEV-12, KT-08, RAW-17, RAW-18 | Peak memory at 50 MP. Add DEV-16 (memory test) first. |
| 4.2 | FILM-03 + MOD-03, FILM-04 + MOD-09 | Film chain computed twice; blur taps. |
| 4.3 | RAW-08, RAW-09, RAW-10, RAW-11, RAW-13, RAW-14, RAW-15, DEV-17 | CPU loops. |
| 4.4 | DEV-06, DEV-07, DEV-09 | GPU bokeh. |
| 4.5 | RAW-12, KT-04, KT-05, KT-15 | Darkroom and gallery response. |

**Phase 5 – Tests for the remaining gaps, then lean**

| Order | Findings |
|---|---|
| 5.1 | TST-06, TST-07, TST-08, TST-09, TST-16, VF-16, MOD-16, RAW-19, RAW-20, DEV-15 |
| 5.2 | MOD-13, FILM-15, DEV-14, DEV-18, VF-17, TST-17 |

### 4.2 Findings that are the same work (do once)

| Do once | Same as |
|---|---|
| FILM-03 | MOD-03 (film chain runs again per prepass) |
| FILM-04 | MOD-09 (`exp()` per blur tap) |
| FILM-01 | DEV-04 (readback and input buffers of the film stage) |
| MOD-08 | FILM-12, grain part (uniform-only terms per pixel) |
| TST-06, TST-07 | VF-16 (viewfinder path and viewfinder bokeh untested) |
| TST-10 | FILM-06 / FILM-16 (non-finite pixels) |
| TST-08 | DEV-15 (encoders checked for structure only) |

### 4.3 Conflict groups (one agent at a time per group)

| Group | Files | Findings |
|---|---|---|
| A | `engine/src/viewfinder/viewfinder.cpp` | VF-01, 02, 03, 04, 06, 07, 11, 12, 13, 17 |
| B | `engine/src/film/view_bokeh.cpp`, `vfbokeh_*.frag` | VF-08, 09, 10 |
| C | `engine/shaders/film.frag`, `film_common.glsl`, generated hooks, `modules/*/stage.glsl` | FILM-02, 12, 13, 15, MOD-04, 05, 08, 11, 12, 13, 14, VF-14, VF-15 |
| D | `engine/src/film/film_pass.cpp`, `tile_blur_prepass.cpp`, blur shaders, halation/adjacency/scene_optics prepasses | FILM-01, 03, 04, 06, 07, 10, 14, MOD-01, 02, 03, 09, 10, DEV-04 |
| E | `engine/src/film/pack.cpp`, `tables.cpp`, `bake_cache.h` | FILM-05, 08, 09, 10, 11, MOD-15 |
| F | `engine/src/develop/merge.cpp` | RAW-01, 03, 07, 08, 16 |
| G | `engine/src/develop/raw.cpp`, `denoise.cpp`, `opcodes.cpp` | RAW-02, 04, 05, 06, 09, 10, 11, 12, 13, 14, 17, 18 |
| H | `engine/src/develop/develop.cpp`, `output.cpp`, encoders | DEV-01, 02, 03, 05, 10, 11, 12, 13, 14 |
| I | `engine/src/develop/bokeh_gpu.cpp`, `bokeh_*.comp` | DEV-06, 07, 08, 09 |
| K | `engine/tests/*`, `engine/run_tests.sh` | all TST, plus the new tests of the other findings (add tests in separate files where you can) |
| L | Kotlin: `ViewfinderCamera.kt`, `ViewfinderController.kt`, darkroom, gallery, `jni.cpp` | all KT, Kotlin part of VF-02, VF-06 |

### 4.4 All findings, by priority

| Done | Id | Title | Kind | Priority | Confidence |
|---|---|---|---|---|---|
| [x] | TST-01 | Golden images can be re-recorded without a trace (c523361; goldens re-recorded 10.12.) | missing test | must | verified |
| [x] | TST-02 | No benchmark: speed claims cannot be checked (86230e4; baseline docs/49-baseline.txt) | missing test | must | verified |
| [x] | TST-03 | A green run can mean that the tests were skipped (b724a75, 3ec8f22) | missing test | must | verified |
| [x] | VF-01 | A new surface size probably never reaches the swapchain (quality levels L2/L3) (284ecaf) | bug | must | likely |
| [x] | TST-04 | Mean and p95 cannot see local errors (d15b210) | missing test | should | verified |
| [x] | TST-05 | `check_parity` skips a case when the size is wrong (0ae05f6) | bug | should | verified |
| done | TST-06 | The real viewfinder path has no pixel test — done: 4a419f9 — AImageReader harness, viewfinder_frame_pixels / film_matches_offscreen / crossfade | missing test | should | verified |
| done | TST-07 | Viewfinder bokeh is smoke-tested only — done: b5e9518 — viewfinder_bokeh_matches_photo_bokeh (limits 0.25 / 0.06 from measurement) | missing test | should | verified |
| [x] | TST-08 | Encoders are checked for structure, not for pixels (7e90a80) | missing test | should | verified |
| [x] | TST-09 | Grain is never checked at photo size (d756f6a) | missing test | should | verified |
| [x] | TST-10 | Negative and non-finite output is invisible to the ΔE tests (048e677) | missing test | should | verified |
| [x] | TST-11 | Every filtered run uploads about 3 GB (d2fe7ff) | speed | should | likely |
| [x] | VF-02 | A lost Vulkan device is never detected; the viewfinder stays black until the app restarts (a42d6e8) | bug | should | verified |
| [x] | VF-03 | Swapchain is rebuilt on every frame when the display transform is not identity (e86f8a8) | bug | should | likely |
| [x] | VF-04 | Detect image is drawn 10 times per second, the depth model takes about 2 (473caa8) | speed | should | verified |
| [x] | VF-05 | Detect image is 320 px, made with one bilinear tap, for a 518 px depth model (c45dacc) | quality | should | verified |
| [x] | VF-06 | The display rate is not tied to the 30 or 15 fps content (bf1c209) | speed | should | needs measurement |
| [x] | VF-07 | During a photo development the whole viewfinder image updates only every third frame when scene optics are on (c77008e) | quality | should | likely |
| [x] | VF-08 | Bokeh layers are rebuilt on the frame thread with two blocking uploads (d31e8a3) | speed | should | needs measurement |
| [x] | VF-16 | The frame path, the meter and the viewfinder bokeh have almost no native tests (b628e80) | missing test | should | verified |
| [x] | FILM-01 | Photo development keeps two full-size fp16 copies of the image (c4302ea (partial: strip readback impossible, encode_output needs whole image)) | memory | should | verified |
| closed | FILM-02 | Reciprocity costs six extra dependent fetches per pixel — closed: no measurable gain (upper bound 117.55 vs 117.8 ms) | speed | should | verified |
| closed | FILM-03 | The exposure chain runs again for every prepass, and the film pass recomputes it — closed: gain too small (upper bound 116.2 -> 114.1 ms), costs an extra fp16 image and precision | speed | should | verified |
| [x] | FILM-04 | Blur passes compute `exp()` per tap and take one texel per tap (b2c8f26 (step 1: linear-paired taps; 116.2 -> 111.3 ms)) | speed | should | verified |
| [x] | FILM-05 | The shader hard-codes table sizes that the pack check leaves open (b9cdfe7) | bug | should | verified |
| [x] | FILM-06 | A NaN or Inf pixel spreads over the whole halo radius (e8f6994) | bug | should | likely |
| closed | FILM-10 | Every bake reads, hashes and converts the pack parts again — closed: no measurable gain (2.5 % of bake) | speed | should | verified |
| [x] | FILM-16 | No test for the failure cases above (e8f6994, 048e677 (NaN test); FILM-05/09 tests in b9cdfe7, 944928c) | missing test | should | likely |
| [x] | MOD-01 | Bloom downscale takes one sample per small pixel (cf7c79d) | quality | should | verified |
| done | MOD-02 | Light-source prepass keeps two or three full-size fp16 images — done: 15bcaad — single-block bloom reads the scene directly, s0 dropped; 12 MP prepass targets 253 → 157 MB, pixels unchanged (sabattier R16F part not done) | memory | should | verified |
| closed | MOD-03 | Prepass sources run the whole film chain again — closed: same as FILM-03 | speed | should | needs measurement |
| done | MOD-04 | New lens modules always run in the viewfinder, each tap decodes sRGB — done: 8905dae — without_hq drops anamorphic, lens_ghosts, coma (user choice 11.12.) | speed | should | needs measurement |
| [x] | MOD-05 | Grey reference of the preset strength runs position-dependent print modules (4c4b94e) | bug | should | likely |
| [x] | MOD-06 | Multi-exposure position uses nearest-neighbour sampling (a8af47b) | quality | should | verified |
| closed | MOD-08 | Grain computes uniform-only values for every pixel — closed: no measurable gain (grain upper bound 155.86 vs 156.16 ms) | speed | should | verified |
| [x] | MOD-10 | Bloom needs about 22 render passes per frame (6d02858; Pixel before/after pending, deferred by the user 11.12.) | speed | should | needs measurement |
| closed | MOD-16 | No test for four cases found above — closed: covered by cf7c79d, a8af47b, 960bb49 | missing test | should | verified |
| [x] | RAW-01 | Burst merge leaves the bottom rows (and right columns) of the reference device unmerged (03d15b1) | quality | should | verified |
| [x] | RAW-02 | Highlight reconstruction makes the fully clipped core darker than the ring around it (1741ce8) | quality | should | verified |
| [x] | RAW-03 | Burst merge mixes clipped and unclipped values, the result is no longer seen as clipped (8f805ad) | quality | should | likely |
| [x] | RAW-04 | BlackLevelDeltaH and BlackLevelDeltaV are ignored (75fed75) | bug | should | verified |
| [x] | RAW-05 | The inverse of the variance stabilisation is biased dark by S/4 (c1c8019) | quality | should | likely |
| [x] | RAW-06 | WarpRectilinear resamples with bilinear interpolation (be5dc59) | quality | should | verified |
| [x] | RAW-07 | Bracket merge needs about 2.2 GB at 50 MP and has no size check (8f34260) | memory | should | verified |
| [x] | RAW-08 | Burst merge: redundant `wsum` plane and slow inner loops (a28a1d7 (clamp-free fast path only)) | speed | should | needs measurement |
| done | RAW-12 | The darkroom preview runs the whole raw stage at full resolution and shrinks afterwards — done: 45073fa — kept RawStage in the darkroom session (user choice 11.12.); open_detail 271 → 87 ms | speed | should | needs measurement |
| [x] | RAW-19 | The fuzz loop stops after `read_dng_memory` (931003b) | missing test | should | verified |
| [x] | DEV-01 | Halation, adjacency, bloom and Mackie lines ignore the film format and the crop; grain uses them (09dab42) | quality | should | verified |
| [x] | DEV-02 | Darkroom preview uses a different film scale than the exported photo (2a5d9d7) | quality | should | verified |
| [x] | DEV-03 | Lanczos resize in linear light can ring to black next to bright edges (55e174b) | quality | should | likely |
| [x] | DEV-04 | Peak memory of the film stage: readback is allocated before the upload, and the GPU input stays alive during encoding (c4302ea) | memory | should | verified |
| [x] | DEV-05 | The resize keeps a full-height intermediate image (2be3fc0) | memory | should | verified |
| [x] | DEV-06 | GPU bokeh: each pixel is put into the box of two layers, but belongs to one (92490c1) | speed | should | verified for the code |
| [x] | DEV-07 | GPU bokeh: the fill passes run in full even when nothing is filled (d01f9b3; Pixel before/after pending, deferred by the user 11.12.) | speed | should | verified for the code |
| [x] | DEV-15 | No on-device test decodes what the JPEG encoder writes (7e90a80) | missing test | should | verified |
| [x] | DEV-16 | No memory test for the file output paths (56fe0bd) | missing test | should | verified |
| closed | KT-01 | Darkroom session is closed without the engine lock — closed: already thread-safe (session owns its pools; device wait under queue_mutex) | bug | should | likely |
| [x] | KT-02 | Fixed sRGB tone curve has too few points near black (fcc54f0) | quality | should | likely |
| [x] | KT-03 | Camera edge sharpening is not switched off for the viewfinder stream (7ec71a8) | quality | should | likely |
| done | KT-04 | Detail tile of the darkroom is 6.25 times the box area, not 2.5 times — done: 240c44d — tile from visible area +25 %, max 2.5/side (user choice 11.12.) | speed | should | verified |
| done | KT-05 | Darkroom allocates new bitmaps for every render — done: 10c79e5 — emulator RSS during drag 440-450 → 377 MB flat; Pixel 11.12., 12 s slider drag: RSS peak +126 MB (240c44d) → +61 MB (10c79e5), 0 GCs both | memory | should | needs measurement |
| [x] | KT-06 | Closing the camera blocks the main thread for up to 4 s (cbca939; needs Pixel measurement) | speed | should | needs measurement |
| done | KT-08 | Large outputs go through Java-heap buffers several times — done: 7f70b5c insertIntoJpeg, 8094d2b GDepth.embed, 1d620c7 WebP written straight into a locked Bitmap (12 MP: Java heap 45 → 0 MB, bytes identical) | memory | should | likely |
| [x] | KT-09 | Photo viewer never shows more than 2400 px, but zooms to 5 times (4feb122) | quality | should | verified |
| [x] | TST-12 | Some tolerances are far wider than the effect they guard (7f36774) | missing test | nice | verified |
| [x] | TST-13 | `golden_pipeline` is one test for 197 cases (9b78ebd) | lean | nice | likely |
| [x] | TST-14 | One thrown exception ends the whole run (4e184c9) | bug | nice | verified |
| [x] | TST-15 | Viewfinder timing has no p95 and no way out of logcat (61ffa20) | missing test | nice | verified |
| [x] | TST-16 | Two controls have a reference on one side only (acf4b27) | missing test | nice | likely |
| [x] | TST-17 | Test messages in German (c837c32) | lean | nice | verified |
| [x] | VF-09 | Final bokeh pass reads the ¼ sums with the wrong scale when the size is not a multiple of 4 (34d5505) | bug | nice | verified |
| [x] | VF-10 | A new bokeh depth is lost when the frame is recorded but not submitted (14ad0fa) | bug | nice | verified |
| [x] | VF-11 | Destroying the viewfinder while the GPU hangs frees objects the GPU still uses (1d80ede, c88a5c5) | bug | nice | verified |
| closed | VF-12 | Meter grid is drawn and read back on every frame — closed: Pixel: meter grid 0.5 of 51 ms per frame; halving saves 0.5 % but halves calibration matches | speed | nice | needs measurement |
| closed | VF-13 | `FilmPass::update` runs twice per frame, and one module input is looked up by name per frame — closed: no measurable gain (<0.005 ms per call) | speed | nice | needs measurement |
| [x] | VF-14 | Viewfinder output is written to 8 bit without dither (d86ed48) | quality | nice | likely |
| closed | VF-15 | Viewfinder shows sRGB only; a Display P3 photo can hold colours the viewfinder cannot show — closed: user decided 11.12.: viewfinder stays sRGB | quality | nice | verified |
| [x] | VF-17 | Small leftovers in `viewfinder.cpp` (088327b) | lean | nice | verified |
| [x] | FILM-07 | `draw()` does not reset the tile origin after a failed strip (b69c80e) | bug | nice | verified |
| [x] | FILM-08 | `load_from_memory` checks the byte count but not the shape (94c1c75) | bug | nice | verified |
| [x] | FILM-09 | A pack with a missing array fails with an unreadable error (944928c) | bug | nice | likely |
| closed | FILM-11 | The bake cache can serve tables of a replaced pack — closed: not reachable (packs change only with an APK update, new pack_dir) | bug | nice | likely |
| closed | FILM-12 | Per-pixel terms that depend only on uniforms — closed: same as MOD-08 | speed | nice | verified |
| closed | FILM-13 | No relaxed precision anywhere in the film shaders — closed: Pixel: mediump 40.35 → 40.08 ms, changes pixels | speed | nice | needs measurement |
| closed | FILM-14 | Each film change compiles the shader module again — closed: no measurable gain (create 4.6 ms) | speed | nice | verified |
| [x] | FILM-15 | Two copies of the XYZ → sRGB matrix with different digits (cd74467) | lean | nice | verified |
| [x] | MOD-07 | Dust scratches are thinner than one viewfinder pixel (960bb49) | quality | nice | verified |
| [x] | MOD-09 | Gaussian blurs compute exp per tap and halation reads its source twice (b2c8f26) | speed | nice | needs measurement |
| [x] | MOD-11 | Scene modules fetch where the result is known (32695ac; Pixel before/after pending, deferred by the user 11.12.) | speed | nice | verified |
| closed | MOD-12 | Three exposure modules each convert log to linear and back — closed: no measurable gain | speed | nice | verified |
| [x] | MOD-13 | The same helper functions are copied into several modules (961d8f6) | lean | nice | verified |
| done | MOD-14 | Every film shader carries all modules behind 41 uniform branches — done: 1e2a58c — spec constants; Pixel vf_typical 36.4 → 20-23 ms, vf_many 94.4 → 79-82 ms | speed | nice | needs measurement |
| [x] | MOD-15 | Two pack functions let NaN switch a module on (5f87b43) | bug | nice | likely |
| closed | RAW-09 | Reading a DNG: per-pixel double division and modulo, plus a full 16-bit copy — closed: no measurable gain (19-20 vs 19-21 ms) | speed | nice | needs measurement |
| closed | RAW-10 | Demosaic: zero fill of the output and a clip map that is always built — closed: no measurable gain (166.3 vs 164.0 ms) | speed | nice | needs measurement |
| closed | RAW-11 | End of `develop_scene`: three full sweeps, one of them on one thread, and a slow meter — closed: no measurable gain (matrix 2-3 ms, scaling 2 ms) | speed | nice | needs measurement |
| closed | RAW-13 | `low_light`: one pass on a single thread and two extra full planes — closed: no measurable gain (28 vs 29 ms) | speed | nice | needs measurement |
| closed | RAW-14 | `fix_hot_pixels` computes a square root for every pixel — closed: no measurable gain (739 vs 746 ms) | speed | nice | needs measurement |
| [x] | RAW-15 | A second thread that calls `parallel_rows` creates its own threads for every section (79ae567; Pixel before/after pending, deferred by the user 11.12.) | speed | nice | needs measurement |
| [x] | RAW-16 | The alignment search range is fixed in raw pixels (8fce6e0) | quality | nice | likely |
| [x] | RAW-17 | Noise estimate without NoiseProfile copies the image into `double` on one thread (27416fd) | memory | nice | verified |
| [x] | RAW-18 | Tag values are stored as `double`: a large byte tag costs eight times its size (4a7facb) | memory | nice | verified |
| closed | RAW-20 | No engine test for highlight reconstruction, merge borders, denoise bias or warp quality — closed: covered by phase 2 RAW commits | missing test | nice | likely |
| [x] | DEV-08 | GPU bokeh: 44 B/px at the peak, 8 of them avoidable; no size limit on the GPU path (316e602 (partial: pos removed, coc kept for CPU fallback)) | memory | nice | verified |
| [x] | DEV-09 | GPU bokeh decides once whether the viewfinder runs (b34793d) | speed | nice | verified |
| [x] | DEV-10 | Preview and viewfinder clip per channel; the saved file maps the gamut differently (a080f1c) | quality | nice | likely |
| [x] | DEV-11 | JPEG XL is fed 8-bit data with the JPEG dither baked in (3651a40) | quality | nice | verified for the code |
| [x] | DEV-12 | TIFF 16: two full copies of the pixels and one `pow` per sample (e143557 (sRGB table part not done)) | memory | nice | verified for the code |
| [x] | DEV-13 | TIFF writer wraps silently above 4 GB of pixels (2c86a62) | bug | nice | verified |
| closed | DEV-14 | JPEG encoder uses the standard Huffman tables — closed: gain 1.6-4 % for a second encode pass | lean | nice | likely |
| [x] | DEV-17 | Float sums in the resize are not vectorised; release has no LTO and `-O2` (8e98b6d) | speed | nice | needs measurement |
| [x] | DEV-18 | The debug build compiles the engine for x86_64 as well (2f5f64e) | lean | nice | likely |
| [x] | KT-07 | Hint session can be closed while the preview thread still reports to it (890c7ab) | bug | nice | likely |
| [x] | KT-10 | ADPF target equals the whole frame interval (103ccb6; needs Pixel measurement) | speed | nice | needs measurement |
| [x] | KT-11 | Raw calibration allocates many small arrays every second (99093d0 (array reuse; lambda cost negligible)) | speed | nice | needs measurement |
| [x] | KT-12 | Viewfinder depth loop runs back to back (debug build only) (36bb311) | speed | nice | likely |
| [x] | KT-13 | JNI: exceptions and non-UTF-8 text can cross the boundary (c2b6906 (bad_alloc part; UTF-8 part already safe)) | bug | nice | likely |
| [x] | KT-14 | Raw statistics use one black level for all four channels (5276492) | quality | nice | verified |
| closed | KT-15 | Gallery re-reads every recipe after each development — closed: already done (RecipeCache) | speed | nice | needs measurement |


## 5. Verdict and limits

**Verdict:** The engine is in good order: no finding corrupts or loses a photo in normal use, and the documented
measured decisions hold. Fix first: the safety net (TST-01 to TST-03), because today a speed or quality change
cannot be proven; then VF-01 (thermal levels may not take effect) and the raw quality group RAW-01, RAW-02, RAW-05.

**Lean:** small. MOD-13, FILM-15, DEV-14, DEV-18, VF-17, TST-17 remove duplicated helpers and leftovers; no
dependency can be removed.

**Not checked:**
- No build, no test run, no device or emulator measurement.
- Lab: `pipeline.py`, `module_bake.py`, `pack_bake.py`, `tone.py`, most `lab/tests` bodies, the lab mirrors of the
  film pass, 11 lab-only modules.
- Engine: `crash.cpp`, `test_golden.cpp`, `test_lens.cpp`, most test bodies outside the TST area,
  `gen/film_settings_params.inc`, `module_ids.h`, body of `pack_modules`, `modules/lateral_ca/ca.py`,
  `modules/toning/engine.cpp`.
- Kotlin: about a third of the KT area (several gallery, viewfinder UI and `core/media` helper files,
  `MainActivity`), all Kotlin tests.
- Docs 16, 10, 25, 29 were not read by the RAW auditor: check RAW-02, RAW-03 and RAW-12 against them before fixing.
- Sharpening, dynamics and dehalo (docs/10): no code was found in the audited files, so they were not audited.
- `engine/third_party/` (libjxl and others) was not audited.

The area reports follow unchanged. Each ends with the decisions the auditor knew and did not report.

## Area TST: Safety net: tests, parity, benchmarks

### Read

Read completely:

- `engine/tests/nlg_test.h`, `test_main.cpp`, `test_sets.h`, `color_util.h`
- `engine/tests/test_film_pass.cpp`, `test_golden.cpp`, `test_reference_photos.cpp`, `test_develop.cpp`, `test_raw.cpp`,
  `test_bokeh.cpp`, `test_output.cpp`, `test_viewfinder.cpp`, `test_metering.cpp`, `test_vulkan.cpp`,
  `test_parallel.cpp`, `test_strength.cpp`, `test_frame_diag.cpp`
- `engine/run_tests.sh`, test part of `engine/CMakeLists.txt` (L100-213)
- `engine/src/util/trace.h`, `engine/src/viewfinder/frame_diag.h`, `engine/src/core/diag.h`
- `engine/shaders/film_common.glsl`, `engine/shaders/film.frag`
- `lab/nlglab/preview.py`, `lab/nlglab/output.py`
- `docs/12` §5-§6, `docs/08` §7, `docs/32` §2-§3 and §10, `docs/38` §3 and §10, `docs/46` §9

Read in part:

- `engine/tests/test_lens.cpp` (L1-80, 392-445, 655-699, rest by grep), `test_pack.cpp` (L88-137, 596-637, rest by grep)
- `engine/tests/test_stack.cpp`, `test_preview_tables.cpp`, `test_bake_cache.cpp`, `test_camera_calib.cpp`,
  `test_film_settings.cpp`, `test_crypto.cpp` (test names and skip conditions only)
- `lab/nlglab/cli.py` (parity export L255-400, `bench` L468-503)
- `lab/tools/perf_chain.py`, `perf_lut.py`, `perf_stage_a.py` (heads), `lab/tools/make_raw_vectors.py` (grep)
- `lab/tests/test_preview.py`, `test_module_parity.py`, `test_lab_output_digest.py` (test names, thresholds, skips)
- `engine/src/viewfinder/viewfinder.cpp` (timing and log parts: L96-131, L1240-1262, L1328-1352)
- `engine/include/nlg/nlg.h` (viewfinder stats), `engine/src/film/film_pass.h` (`OffscreenRenderer` interface)
- `app/src/androidTest/kotlin/app/nlg/ViewfinderCostProbe.kt` (L1-60)
- `docs/41` (headings only)

Listed only: `lab/tests/*` (33 files), JVM tests in `core/*/src/test`, `feature/*/src/test`, `app/src/test`,
instrumented tests in `app/src/androidTest`.

### Not read

- `lab/nlglab/pipeline.py`, `module_bake.py`, `pack_bake.py`, `tone.py`. The task asked for them. I ran out of budget.
  Effect: I did not check the exact model against the preview chain, and not the lab bake against the C++ bake.
  `pack_bake_*_matches_lab` (4e-3 on tables) guards the bake; I trust that test without reading the lab side.
- Bodies of most `lab/tests/*`, among them `test_bokeh.py`, `test_gen_modules.py`, `test_module_bake.py`, `test_pack.py`.
- `engine/src/film/film_pass.cpp` (how the uniform block is filled). The lab-versus-engine comparison in this report
  covers the shader text against `preview.py` only.
- `engine/shaders/gen/module_hooks.glsl` and the module `stage.glsl` / `lab.py` pairs.
- Bodies of the JVM tests and of the instrumented tests (`JxlCaptureTest`, `MergeSpeedProbe`, `PowerMeasurement`, ...).
- `docs/41` text.

### Render path, guarding test, metric

"Lab" means the lab preview chain (numpy mirror of the shader with the same fp16 tables). "Self" means the engine is
compared with an image that the engine recorded earlier.

| Render path | Guarding test | Metric and threshold | Verdict |
|---|---|---|---|
| Film shader, core chain per film (5 sets) | `film_shader_matches_lab*` → `check_parity` (`test_film_pass.cpp:225-373`) | ΔE2000 mean ≤ 0.5, p95 ≤ 1.0 against lab; no max | guarded, blind to local errors (TST-04) |
| Film shader, each module | same test, module cases from `parity.json`; lab test `test_every_module_has_parity` | same; random modules by statistics (`check_parity_stats`) | guarded |
| Film shader, 197 fixed cases | `golden_pipeline` (`test_golden.cpp`) | mean ≤ 0.1, p95 ≤ 0.3 against self | self only (TST-01) |
| Viewfinder film chain (camera input, sRGB out) | `OffscreenRenderer` with `camera_input`; `viewfinder_without_hq_skips_extras_and_ca` | on/off effects only | the real `Viewfinder::frame` path has no pixel test (TST-06) |
| Viewfinder lateral CA approximation | `lens_lateral_ca_viewfinder_matches_photo` (`test_lens.cpp:392-445`) | worst < 25 % of the effect | loose (TST-12) |
| Full development (DNG → image) | `develop_matches_lab` (`test_develop.cpp`, 3 small DNGs) | mean ≤ 0.3, p95 ≤ 1.0; grain off, lateral CA 0, bloom 0 | guarded for colour; no grain, no real photo size |
| Darkroom proxy | `darkroom_proxy_matches_lab` | mean ≤ 0.3, p95 ≤ 1.0 | guarded |
| Real photos (2 private DNGs × pack films) | `reference_photos` | mean ≤ 0.1, p95 ≤ 0.3 against self | self only, needs private data |
| Halation | parity cases `halation`, `lamp_halation`; golden `halation` | mean/p95 as above | lamp case affects few pixels (TST-04) |
| Grain statistics | `check_parity_stats` (sd, channel correlation, autocorrelation); `film_shader_grain_layer_share_*` | tolerance from `parity.json`; ratios 0.7 / 0.8-1.4 | guarded at chart size only (TST-09) |
| Bokeh CPU | `bokeh_matches_lab` | mean rel < 1 %, worst < 10 % (denominator `|want| + 0.02`) | guarded |
| Bokeh GPU | `bokeh_matches_lab` (checks the GPU path ran), `bokeh_gpu_bands_with_viewfinder_equal_whole` | same; bands bit-identical | guarded |
| Viewfinder bokeh (`vfbokeh_*.frag`) | `bokeh_viewfinder_prepare_states` (`test_bokeh.cpp:718`) | states only, no pixels | smoke only (TST-07) |
| HDR merge (bracket, burst) | `bracket_merge_matches_lab`, `burst_merge_matches_lab` | ≤ 1.01 LSB, ≤ 0.1 % pixels over 0.5 LSB | guarded (synthetic) |
| Denoise | `raw_stage_matches_lab` (noise cases) | XYZ abs/rel 1e-4 against lab | guarded for parity; no quality metric |
| Demosaic | `demosaic_*`, `raw_stage_matches_lab` | exact / 1e-4 | guarded |
| Raw stage timing and memory | `develop_memory_12mp`, `merge_speed_12mp` | peak ≤ 26 bytes/pixel; times printed only | memory guarded, speed not (TST-02) |
| Output: dither, size, gamut, ICC | `test_output.cpp` | row parity, tag sums 2e-3 | guarded |
| Output: JPEG, TIFF encoders | `jpeg_and_tiff_structure`, `develop_to_jpeg_file` | markers, header, file size | smoke only (TST-08) |
| Output: JXL | no native test (only `JxlCaptureTest` in the app) | none | no guard (TST-08) |
| Strips and tiles | `film_shader_tiles_equal_whole` (rel 2e-3), `film_shader_region_equals_whole` (≤ 1/255), golden `*_tiled`, `develop_memory_12mp` (750 and 64 rows byte-identical) | as named | guarded |
| Rotation and mirror, photo | `encode_output_all_orientations` (3×2 image) | ≤ 4/255 | guarded, loose |
| Rotation and mirror, viewfinder | `test_viewfinder.cpp` | matrix math only | no rendered pixel (TST-06) |
| Metering | `meter_*` (CPU, raw), `test_metering.cpp` (logic) | lab constants | CPU guarded; `meter.frag` and `viewfinder/meter.cpp` have no test (TST-06) |
| Bake (tables) | `pack_bake_*_matches_lab` (`compare_case`) | tables rel ≤ 4e-3, scalars 1e-4 | guarded |
| Speed of any path | none | prints only | no guard (TST-02) |

### Findings

#### TST-01 Golden images can be re-recorded without a trace
- **Where:** `engine/run_tests.sh:212-221`, `engine/run_tests.sh:261-275`, `engine/tests/test_golden.cpp:139-153`,
  `engine/tests/test_reference_photos.cpp` (record mode), `docs/46-modules.md` §9 ("Golden images")
- **Kind:** missing test
- **Priority:** must
- **Confidence:** verified
- **What this is:** 197 golden images and the reference-photo captures. The engine records them itself. They live in
  `lab/out/golden` and `lab/out/refphotos`. Both folders are gitignored (`git ls-files lab/out` is empty).
- **Problem:** The goldens are the tightest check we have (mean ≤ 0.1, p95 ≤ 0.3). But `NLG_GOLDEN_RECORD=1` replaces
  all of them with the current output. Nothing stores which commit recorded them. Concrete case: an agent changes the
  A-LUT lookup, `golden_pipeline` fails with mean 0.2, the agent re-records, the next run is green. The lab parity
  (mean ≤ 0.5) still passes, so nobody sees the shift. Second case: `NLG_GOLDEN_RECORD=new` records every missing case
  silently; a renamed case gets a fresh image and no comparison.
- **Fix:** (1) On record, write `golden/BASELINE.txt` with the git commit, the dirty flag, the device name and the date.
  `golden_pipeline` prints this line in every run. (2) Before the optimisation work starts, record once at the start
  commit and copy the folder to `lab/out/golden.base`. (3) Rule for the implementing agents: never run with
  `NLG_GOLDEN_RECORD=1`; `new` only for cases they added; a failed golden needs a reason in the commit message.
  (4) `run_tests.sh` refuses `NLG_GOLDEN_RECORD=1` when `git status` is dirty, unless `NLG_GOLDEN_FORCE=1` is set.
- **Verify:** Record, change one constant in `film_common.glsl`, run `golden_pipeline`: it fails and prints the
  baseline commit. Try to record with a dirty tree: the script stops.
- **Depends on / conflicts with:** Needed before any finding of the other auditors that changes pixels.
- **If we skip it:** "Pixels unchanged" cannot be proven. A regression can be accepted by one environment variable.

#### TST-02 No benchmark: speed claims cannot be checked
- **Where:** `engine/tests/test_lens.cpp:660-699` (`bench_bloom`), `engine/tests/test_raw.cpp:1313` (`merge_speed_12mp`),
  `engine/tests/test_develop.cpp:585` (`develop_memory_12mp`), `engine/tests/test_pack.cpp:88-137` (`compare_case`),
  `engine/src/util/trace.h`, `engine/src/viewfinder/viewfinder.cpp:1335-1349`
- **Kind:** missing test
- **Priority:** must
- **Confidence:** verified
- **What this is:** All speed numbers today are `printf` lines inside correctness tests. There is no baseline file, no
  comparison and no threshold. `trace::Scope` writes ATrace sections only. The viewfinder logs a 5 s mean to logcat.
  The lab has `nlglab bench` and `tools/perf_*.py`, but they measure the Python model, not the engine.
- **Problem:** An agent that claims "development 20 % faster" has no command that prints before and after in the same
  form. Each number is one run, so noise is unknown. The existing prints are mixed with file reads and lab compares.
- **Fix:** Smallest harness, no new binary: one new file `engine/tests/bench.cpp` in `nlg_engine_tests` (add it to
  `engine/CMakeLists.txt`), tests named `bench_*`, so `bash engine/run_tests.sh bench_` runs only them. Each test runs
  1 warm-up and 7 timed repeats and prints one line:
  `BENCH name=<id> n=7 ms_min=<x> ms_med=<x> ms_max=<x> peak_mb=<VmHWM> hash=<fnv64 of output bytes>`.
  Cases, all from inputs that exist today:
  1. `bench_film_vf_<set>_{hq,nohq}`: 1440×1080 checker scene from `bench_bloom`, `camera_input` on,
     `OffscreenRenderer::render_half`, for the 5 `kSets`. This is the viewfinder film chain without swapchain.
  2. `bench_bake_<film>`: `Pack::bake` per pack film (the call that `compare_case` already times); hash over the tables.
  3. `bench_develop_12mp`: `raw_ref/large_12mp/input.dng` through `Developer::develop`; print also the `Result` fields
     (`raw_ms`, `bake_ms`, `render_ms`, `upload_ms`, `gpu_ms`, `tiles`) and `last_raw_timings()`.
  4. `bench_bokeh_{cpu,gpu}`: the 1200×900 grid scene and the generated depth file from `test_bokeh.cpp`.
  5. `bench_merge_12mp`: the body of `merge_speed_12mp`.
  Add `lab/tools/bench_compare.py`: reads two saved outputs, prints per case the change of `ms_med` in percent and
  `hash same|DIFFERENT`. Exit 1 when a hash differs, unless `--allow-pixels` is given. Then the agent runs the golden
  and parity tests as the pixel proof for that case.
  Limits to state in the file head: the emulator runs on MoltenVK on the Mac host, so only the ratio before/after on
  the same machine counts. GPU memory of the emulator lives in the host and is not in `VmHWM`. Random modules (grain)
  need a fixed `frame` so that the hash is stable.
- **Verify:** Run `bench_` twice on the same build: all hashes equal, `ms_med` within about 5 %. If a hash differs
  between two runs of the same build, that case is not deterministic; record this in the test and compare by ΔE there.
- **Depends on / conflicts with:** TST-01 (pixel baseline). Every speed finding of the other auditors needs it first.
- **If we skip it:** Speed work is judged by single log lines. Slowdowns of other paths go unseen.

#### TST-03 A green run can mean that the tests were skipped
- **Where:** `engine/tests/test_film_pass.cpp:228-231`, `engine/tests/test_develop.cpp:58` and `:119`,
  `engine/tests/test_raw.cpp:1108-1111`, `engine/tests/test_lens.cpp:88,111,184,210,224,288,320,341,366,421,427`,
  `engine/tests/test_pack.cpp:221,230,250,406,417,604,691,734,781,813,826,1118,1499,1606,1622,1729`,
  `engine/tests/test_bake_cache.cpp:180,194,230`, `engine/tests/test_stack.cpp:97,140,178`,
  `engine/tests/test_preview_tables.cpp:80,142,167,235,247`, `engine/tests/test_bokeh.cpp:718` (no device),
  `engine/run_tests.sh:126-133`
- **Kind:** missing test
- **Priority:** must
- **Confidence:** verified
- **What this is:** Tests return early when their reference data is missing. Some print "skipped", many print nothing.
  A skipped test counts as passed. The framework has no skip counter.
- **Problem:** Concrete case: the lab export of one set fails (for example after a lab change), `parity.json` is not
  there, `film_shader_matches_lab` prints one line and passes. In `test_lens.cpp` and `test_pack.cpp` there is not even
  a line. `run_tests.sh` builds a `pack_ref` case only when its `manifest.json` is missing, so a half-written folder
  from an aborted export stays in use.
- **Fix:** Add `SKIP(msg)` to `nlg_test.h`. It prints, counts and returns. `test_main.cpp` prints "N skipped" and
  returns exit 1 when `NLG_REQUIRE_DATA=1` and N > 0. `run_tests.sh` sets `NLG_REQUIRE_DATA=1` by default; the lab data
  is generated by the same script, so on a normal run nothing may be missing. Replace every silent `return` listed
  above with `SKIP`.
- **Verify:** Rename one `parity.json` on the device and run `film_`: exit 1 and the skip is listed.
- **Depends on / conflicts with:** `reference_photos` and the three `stack_*` tests need private data; they keep a
  plain skip that the strict mode ignores (allow-list by test name).
- **If we skip it:** After a refactoring an agent reports "tests green" although the guarding tests did not run.

#### TST-04 Mean and p95 cannot see local errors
- **Where:** `engine/tests/test_film_pass.cpp:341-344`, `engine/tests/test_golden.cpp:153`,
  `engine/tests/test_develop.cpp:79`, `engine/tests/test_reference_photos.cpp` (same form),
  `lab/nlglab/cli.py` (parity input "lamp": 8×8 px, Y 3000 on Y 0.03)
- **Kind:** missing test
- **Priority:** should
- **Confidence:** verified
- **What this is:** All image comparisons pass on mean ΔE and the 95 % quantile. The maximum is printed, not checked.
- **Problem:** An error on fewer than 5 % of the pixels passes at any size. Arithmetic for the lamp case: the image has
  454 × 306 = 138 924 pixels. A halo error of ΔE 10 on 300 pixels moves the mean by 0.02 and does not move p95. The
  same holds for seams between strips in cases that are not in the tile tests, for edges of prepass textures and for
  single hot pixels. The speed work will touch exactly these places (prepass size, strips, blur radii).
- **Fix:** Add a third bound to all four tests: p99.9 and max. Take the limits from a run of the current code: print
  them once, then set limit = measured value × 1.5 per group (core cases, module cases, lamp cases). For
  `lamp_halation` add a region metric: mean ΔE inside a 64×64 window around the lamp.
- **Verify:** Scale the halation strength by 1.2 in the shader only. Today `lamp_halation` passes; with the new bound it
  must fail.
- **Depends on / conflicts with:** Needs one measuring run on the emulator to set the numbers.
- **If we skip it:** Halo, seam and edge regressions pass all parity and golden tests.

#### TST-05 `check_parity` skips a case when the size is wrong
- **Where:** `engine/tests/test_film_pass.cpp:329`, `engine/tests/test_develop.cpp:58`,
  `engine/tests/color_util.h` (`read_floats`)
- **Kind:** bug
- **Priority:** should
- **Confidence:** verified
- **What this is:** `if (out.size() != expected.size()) continue;` in the parity loop. `read_floats` does not check the
  file size. In `develop_matches_lab`, `if (res.linear.empty()) continue;`.
- **Problem:** When the render fails, or the reference file is short or missing, the case is dropped with no `CHECK`
  and no line. The test stays green. Concrete case: a module case whose render returns an error after a refactoring of
  the prepasses gives an empty `out`; if the error `CHECK` above it is weakened or the reference is truncated, nothing
  fails.
- **Fix:** Replace both `continue` with `CHECK_MSG(out.size() == expected.size(), name + ": size")` and
  `CHECK_MSG(!res.linear.empty(), name)` followed by `continue`. Let `read_floats` return false on a short read.
- **Verify:** Truncate one `<case>.bin` on the device: the test fails and names the case.
- **Depends on / conflicts with:** none
- **If we skip it:** Single cases can drop out of the parity test without notice.

#### TST-06 The real viewfinder path has no pixel test
- **Where:** `engine/src/viewfinder/viewfinder.cpp` (`Viewfinder::frame`), `engine/shaders/viewfinder.frag`,
  `engine/shaders/viewfinder.vert`, `engine/shaders/meter.frag`, `engine/src/viewfinder/meter.cpp`,
  `engine/tests/test_viewfinder.cpp`, `engine/tests/test_bake_cache.cpp:178-227`
- **Kind:** missing test
- **Priority:** should
- **Confidence:** verified
- **What this is:** The film chain of the viewfinder is tested through `OffscreenRenderer` with `camera_input`. The
  class `Viewfinder` itself (AHardwareBuffer import, rotation and mirror on the GPU, crossfade on film change, display
  lift, GPU meter grid, swapchain pass) is only created in `viewfinder_prebake_then_set_uses_cache`. No test calls
  `frame` (`grep` for `nlg_viewfinder_frame` and `.frame(` in `engine/tests` finds nothing). `test_viewfinder.cpp`
  checks the transform matrix as numbers.
- **Problem:** docs/32 and docs/38 name the viewfinder as the main target for speed work. A change in `frame` that
  swaps two timestamps, breaks the crossfade weight, rotates the wrong way for 90°/270° or feeds the meter a wrong grid
  passes every native test. Only the manual check on the Pixel would find it.
- **Fix:** One native test `viewfinder_frame_pixels`: create an `AImageReader` (RGBA_8888, CPU read), attach its
  `ANativeWindow` with `nlg_viewfinder_attach`, allocate an RGBA `AHardwareBuffer` with a 4-colour quadrant pattern,
  call `nlg_viewfinder_frame` for rotation 0/90/180/270 and mirror on/off, read the image back. Check the quadrant
  order exactly, and with a film set compare the centre patches with `OffscreenRenderer` (`camera_input`) at ΔE ≤ 1.
  A second case sets a new film and checks that the frames during the crossfade lie between the two films.
- **Verify:** Flip the sign of the rotation in `fill_transform` call site: the new test fails.
- **Depends on / conflicts with:** The emulator imports RGBA buffers (docs/12 §6), so the test runs there. If the
  swapchain on an `AImageReader` window is refused by MoltenVK/gfxstream, the test must skip with a message (needs one
  try on the emulator).
- **If we skip it:** Viewfinder changes are guarded by a manual look only.

#### TST-07 Viewfinder bokeh is smoke-tested only
- **Where:** `engine/tests/test_bokeh.cpp:718` (`bokeh_viewfinder_prepare_states`), `engine/shaders/vfbokeh_*.frag`
- **Kind:** missing test
- **Priority:** should
- **Confidence:** verified
- **What this is:** The photo bokeh (CPU and GPU) is compared with the lab. The viewfinder bokeh has its own six
  shaders. Its test checks prepare/active states and returns silently without a device.
- **Problem:** No test reads a pixel from the viewfinder bokeh. A wrong layer order, a wrong normalisation or a
  mirrored depth map passes.
- **Fix:** Render the 1200×900 grid scene with the generated depth file through the viewfinder bokeh prepass into an
  offscreen target. Compare with the CPU photo bokeh of the same scene, downscaled to the same size: mean relative
  error ≤ 10 %, and the in-focus band must be equal within 2 %. Add the case to the goldens as well.
- **Verify:** Invert the depth in `vfbokeh_prep.frag`: the test fails.
- **Depends on / conflicts with:** The tolerance needs one measurement; the viewfinder bokeh is an approximation by
  design.
- **If we skip it:** Speed work on the bokeh bands (docs/38 round 9) has no pixel guard.

#### TST-08 Encoders are checked for structure, not for pixels
- **Where:** `engine/tests/test_output.cpp:183` (writes `nlg_jpeg_pattern_444/420.jpg`), `jpeg_and_tiff_structure`,
  `develop_to_jpeg_file`; no JXL test in `engine/tests`
- **Kind:** missing test
- **Priority:** should
- **Confidence:** verified
- **What this is:** The JPEG test checks markers, the TIFF test checks the header, the develop-to-file test checks
  size and ICC presence. The JPEG test writes two pattern files to `/data/local/tmp` "for the quality check in the
  lab". No file in `lab/`, `engine/` or `docs/` reads them (`grep nlg_jpeg_pattern` finds only the writer). JXL has no
  native test.
- **Problem:** A change in the encoder path (threads, strip-wise encoding, chroma subsampling, quantisation tables)
  that damages the image but keeps the markers passes. Concrete case: strip-wise JPEG encoding with a wrong restart
  offset shifts every strip by one MCU row; the structure test stays green.
- **Fix:** In `run_tests.sh`, pull the pattern files (and one TIFF16, one JXL if the engine writes it) after the run.
  A lab test decodes them with the decoder the lab already uses and compares with the known pattern: PSNR ≥ a limit
  taken from the current output minus 1 dB; TIFF16 exact. Delete the files on the device afterwards.
- **Verify:** Lower the JPEG quality by 20 in the test call: the lab check fails.
- **Depends on / conflicts with:** Check first which image decoder the lab environment has; do not add a new
  third-party package for this.
- **If we skip it:** The last stage before the user's file has no quality guard.

#### TST-09 Grain is never checked at photo size
- **Where:** `engine/tests/test_develop.cpp` (`no_grain` in `develop_matches_lab`, `darkroom_proxy_matches_lab`),
  `engine/tests/test_golden.cpp` (`grain = 0` except case "grain", frame 0),
  `engine/tests/test_film_pass.cpp:138-216` (`check_parity_stats`), `docs/46-modules.md` §9 (grain note)
- **Kind:** missing test
- **Priority:** should
- **Confidence:** verified
- **What this is:** Grain statistics are compared with the lab on the 454×306 chart at 79 µm per pixel. docs/46 §9
  says that at this scale the grain size acts like the strength. All development tests switch grain off.
- **Problem:** At photo size (a few µm per pixel) the grain structure is resolved. No test sees it there. A change of
  the grain lookup, the µm-per-pixel rule or the tile origin for grain passes all tests if the standard deviation at
  79 µm stays the same. The strips test uses `frame=7` with grain on, so seams are covered; the statistics are not.
- **Fix:** One statistics case at fine scale: a flat grey scene of 1024×1024 with `um_per_px` of a 12 MP frame, lab
  and engine, compared with `check_parity_stats` including the autocorrelation at lags 1, 2, 4, 8.
- **Verify:** Double the grain size in the engine only: today green, with the new case red.
- **Depends on / conflicts with:** Lab and engine must get the case together (module `grain`, generator check).
- **If we skip it:** The grain look of real photos can drift without a failing test.

#### TST-10 Negative and non-finite output is invisible to the ΔE tests
- **Where:** `engine/tests/color_util.h` (`to_lab` clamps below 0), `engine/tests/test_film_pass.cpp:330-344`,
  `engine/tests/test_develop.cpp:60-79`; finite check exists only in `engine/tests/test_golden.cpp:39`
- **Kind:** missing test
- **Priority:** should
- **Confidence:** verified
- **What this is:** `to_lab` clamps negative components to 0 before the conversion. The parity and develop tests do
  not count NaN or Inf.
- **Problem:** The last commit (`0032c1b`, keep_light) fixed black edges from negative light. Such a value in the
  linear output maps to the same Lab as 0, so ΔE is 0. NaN makes `std::sort` undefined; the p95 is then arbitrary.
- **Fix:** Before the ΔE loop in both tests: count non-finite values (`CHECK == 0`) and compare the minimum of `out`
  with the minimum of `expected` (`CHECK(min_out >= min_expected - 1e-3)`).
- **Verify:** Remove the `max(d, lo)` in `keep_light` in the shader: the bloom-with-CA case must fail on the minimum.
- **Depends on / conflicts with:** none
- **If we skip it:** The class of error that was just fixed can come back unseen in the lab parity tests.

#### TST-11 Every filtered run uploads about 3 GB
- **Where:** `engine/run_tests.sh:103,185-186,205,211,219,294-296`
- **Kind:** speed
- **Priority:** should
- **Confidence:** likely
- **What this is:** The script pushes all preview sets (607 MB), `pack_ref` (2.2 GB), `raw_ref` (125 MB), `bokeh_ref`
  and the goldens (314 MB) for every run and deletes them at the end. The comment at L294 still says ≈ 600 MB. The
  pushes do not depend on the test filter.
- **Problem:** The agents must run filtered tests after every step (AGENTS.md). A run of `bench_` or `lens_vignette`
  pays the full upload. This also explains part of the emulator disk pressure named at L294.
- **Fix:** Map the filter to data groups at the top of the script (for example `film_`, `golden` → preview + pack_ref +
  golden; `raw_`, `develop`, `merge` → raw_ref + packs; `bokeh` → bokeh_ref; `bench_` → raw_ref/large_12mp + packs).
  Push only the needed groups. No filter means all groups. Optional: `NLG_KEEP_DATA=1` keeps the data and pushes with
  `adb push --sync`.
- **Verify:** Time `bash engine/run_tests.sh bokeh_` before and after; test results unchanged.
- **Depends on / conflicts with:** TST-03: with strict skips a wrong mapping shows up at once as an error.
- **If we skip it:** Slow loops; agents will run fewer tests.

#### TST-12 Some tolerances are far wider than the effect they guard
- **Where:** `engine/tests/test_lens.cpp:392-445` (`worst < 0.25 * total`), `engine/tests/test_film_pass.cpp:1303`
  (ratios 0.7 and 0.8-1.4), `engine/tests/test_film_pass.cpp:1053` (`film_standard_modules_change_image`, effect > 1e-4
  only), `engine/tests/test_develop.cpp` (`develop_applies_all_settings`, effect > 1e-4 only),
  `engine/tests/test_output.cpp` (`encode_output_all_orientations`, ≤ 4/255), `engine/tests/test_film_pass.cpp:344`
- **Kind:** missing test
- **Priority:** nice
- **Confidence:** verified
- **What this is:** Checks that only prove "something changed" or allow 25 % error.
- **Problem:** They guard wiring, not values. That is fine as long as the parity tests cover the same path. For two
  of them nothing else does: the viewfinder lateral CA approximation (25 %) and the orientation of the encoded photo
  (4/255 on a 3×2 image). The preview parity limit (0.5 / 1.0) equals docs/12 §6, so it is not too loose by the
  document; but the printed values are not tracked, so a rise from, say, 0.1 to 0.45 passes.
- **Fix:** Print the measured value in each of these tests (most already do). Let the bench compare script from TST-02
  also read the `ΔE2000 mean … p95 … max …` lines and report every case whose mean rose by more than 0.05 between two
  runs. No threshold change needed.
- **Verify:** Run the compare script on two outputs with a deliberate small shader change; the rise is listed.
- **Depends on / conflicts with:** TST-02
- **If we skip it:** Quality can drift inside the limits step by step.

#### TST-13 `golden_pipeline` is one test for 197 cases
- **Where:** `engine/tests/test_golden.cpp:94-158` (`done` keeps every render of a set), `docs/12` §6 ("Golden and
  reference photos run separately because of the emulator memory")
- **Kind:** lean
- **Priority:** nice
- **Confidence:** likely
- **What this is:** One `TEST` runs 5 × 18 core cases, 44 creative, 40 recipe and 23 look-file cases. Per set it keeps
  all results in memory for the strips comparison and the effect check.
- **Problem:** The substring filter cannot select a group. An agent that changes one module must run all 197 cases.
  The kept results are small (454×306×3 floats ≈ 1.7 MB each), so they are not the memory problem. The more likely
  cause of the "run separately" rule is that both tests keep packs, tables and Vulkan objects alive in one process next
  to the pushed data on a small emulator disk and RAM. I did not measure this.
- **Fix:** Split into `golden_core_<set>`, `golden_creative`, `golden_recipe2`, `golden_look_files` with one shared
  helper. Each test frees its renderer at the end. Then measure `VmHWM` per test; if `reference_photos` after the
  goldens still fails in one process, the leak is in the engine teardown and is a finding of its own.
- **Verify:** `bash engine/run_tests.sh golden_creative` runs 44 cases; the full `golden_` run has the same 197 lines.
- **Depends on / conflicts with:** TST-01 (keep the file names of the goldens unchanged).
- **If we skip it:** Slower loops only.

#### TST-14 One thrown exception ends the whole run
- **Where:** `engine/tests/test_main.cpp:8` (loop calls `c.fn()` without `try`), `engine/run_tests.sh:261-275`
- **Kind:** bug
- **Priority:** nice
- **Confidence:** verified
- **What this is:** The test runner has no exception handling.
- **Problem:** `std::bad_alloc` on the emulator (the known memory limit) or an exception from `std::stoi` in a test
  helper aborts the process. The remaining tests do not run and there is no summary line. The script then reports a
  non-zero status, which is correct, but the cause looks like a crash of the engine.
- **Fix:** Wrap `c.fn()` in `try { } catch (const std::exception& e)` and `catch (...)`, count it as a failure with the
  test name and the message, and go on.
- **Verify:** Add a throwing dummy test locally: the run finishes and reports one failure.
- **Depends on / conflicts with:** none
- **If we skip it:** Harder diagnosis after memory problems.

#### TST-15 Viewfinder timing has no p95 and no way out of logcat
- **Where:** `engine/src/viewfinder/viewfinder.cpp:1240-1255,1328-1352`, `engine/include/nlg/nlg.h:55-75`
  (`nlg_viewfinder_stats`), `app/src/androidTest/kotlin/app/nlg/ViewfinderCostProbe.kt`, `docs/32` §2-§3
- **Kind:** missing test
- **Priority:** nice
- **Confidence:** verified
- **What this is:** The engine measures CPU record time, wait times and three GPU spans per frame. It prints the mean
  of a 5 s window to logcat. The stats struct has only `last_ms` and `mean_ms`. `ViewfinderCostProbe` samples `lastMs`
  15 times.
- **Problem:** docs/32 §2 sets the goal as p95 ≤ 12 ms and docs/32 §3 asks for p50/p95. Neither is available. The GPU
  split per pass is not reachable from the probe, so a speed change of one pass on the Pixel must be read by hand from
  the log.
- **Fix:** Keep the last 256 frame times in a ring in `Timing`; add `p50_ms`, `p95_ms`, `gpu_meter_ms`, `gpu_pre_ms`,
  `gpu_film_ms` to `nlg_viewfinder_stats` (append at the end of the struct). Let the probe print them in one table.
- **Verify:** Run the probe on the emulator; the table shows all columns; the 5 s log line agrees with the mean.
- **Depends on / conflicts with:** JNI and the Kotlin `Stats` class must get the same fields. Pixel runs only on the
  user's request (AGENTS.md).
- **If we skip it:** The emulator bench (TST-02) stays the only number; the real target device is judged by eye.

#### TST-16 Two controls have a reference on one side only
- **Where:** `lab/nlglab/preview.py:739-740` (`_gray_balance`, integrate-to-gray), `lab/presets/output/lab-scan.yaml:11`,
  `engine/shaders/film_common.glsl:317-327` (scan branch, no such step); `lab/nlglab/preview.py` (`LAB_UNSUPPORTED`
  with `core.shadows`), `engine/shaders/film_common.glsl:302,329,336` (`f.out_kind.z`)
- **Kind:** missing test
- **Priority:** nice
- **Confidence:** likely
- **What this is:** The lab scan output can balance the image to grey from image statistics. The shader has no such
  step. The engine control "shadows" (stray light) is refused by the lab (`test_shadows_not_in_lab_rejected`).
- **Problem:** For the rest of the core chain I compared the shader text with `preview.py` line by line (A-LUT
  coordinates, reach map, s axis, `-12` floor, reciprocity, D curves, B-LUT, all five output kinds, neutral reference,
  strength mix). I found no difference in constants, order or clamps. These two points are the exceptions: an output
  preset `lab-scan` rendered by the lab differs from the engine by design, and `core.shadows` ≠ default has no lab
  reference. If a pack ever ships `lab-scan`, the parity test for it must fail or be wrong.
- **Fix:** (1) A lab test that asserts no pack output uses `grayBalance: integrate-to-gray` (or the parity export
  refuses it). (2) Add `core.shadows` to the lab preview (the formula is one line: `(x + f) / (1 + f)` with the
  control added to `flare`) and add one parity case, or add one golden case with shadows ≠ 0 if none exists.
- **Verify:** `cd lab && .venv/bin/python tools/gen_modules.py --check`, lab tests, then `bash engine/run_tests.sh film_`.
- **Depends on / conflicts with:** Film-model change: lab and engine together.
- **If we skip it:** A regression in the shadows control is caught only by self-recorded goldens, if at all.

#### TST-17 Test messages in German
- **Where:** `engine/tests/test_golden.cpp:139` ("aufgenommen"), `engine/tests/test_raw.cpp:1126-1127`
  ("Belichtungsmesser", "ausgefressen"), `engine/src/viewfinder/viewfinder.cpp:1287` ("Langer Frame"), further
  leftovers such as "gebacken", "Vorschaubild" in `engine/tests`
- **Kind:** lean
- **Priority:** nice
- **Confidence:** verified
- **What this is:** Leftovers from before the translation of the project.
- **Problem:** AGENTS.md sets English as the project language. A compare script that greps log lines (TST-02, TST-12)
  must know both languages.
- **Fix:** Translate the strings. Check that no script or doc greps the old text (`grep -rn "Langer Frame" .`).
- **Verify:** `grep -rnE "aufgenommen|ausgefressen|Belichtungsmesser|Langer Frame|gebacken|Vorschaubild" engine` is empty.
- **Depends on / conflicts with:** none
- **If we skip it:** Cosmetic only.

### Notes on determinism (no finding of their own)

- **Grain and other random modules:** the shader uses the sine hash `hash12`. It rounds differently on GPU and in
  numpy. That is why these cases are compared by statistics. Between two runs on the same device the result is stable
  as long as `frame` is fixed; the golden case "grain" uses frame 0.
- **Emulator against Pixel:** the goldens belong to one device (docs/46 §9). A golden from the emulator says nothing
  about the Pixel. The lab parity tests are the only device-independent pixel check.
- **fp16:** tables are fp16 on both sides; the bake comparison allows 4e-3 relative, the strips comparison 2e-3
  relative with a floor of 0.05. `develop_memory_12mp` shows that strips of different height give byte-identical 8-bit
  output, so an output hash is a valid "unchanged" proof for the development path on one device.
- **Not proven today:** that two runs of the film pass at viewfinder size give identical fp16 bytes. The bench in
  TST-02 prints the hash twice and so answers it.

### Known decisions I did not report

- `reference_photos` fails, and does not skip, when `NLG_REFPHOTOS` is not set (docs/12 §6: contributors run with a
  filter). Consequence only: an unfiltered run is never green, so "full suite green" cannot be an acceptance rule.
- Golden images are local and per device (docs/46 §9). I reported only the missing provenance (TST-01).
- Random modules are compared by statistics, not by pixels (docs/46 §9).
- Preview parity limit 0.5 / 1.0 and development limit 0.3 / 1.0 follow docs/12 §6.
- The engine is compared with the lab preview chain, not with the exact spectral model; the exact model is checked in
  the lab (`test_matches_exact_model`, `nlglab bench`).
- `raw_stage_matches_lab` uses an absolute tolerance of 1e-4 below 1.0. I checked it: the scene is metered to grey
  ≈ 0.18, so the bound is tight enough also for night cases.
- The viewfinder lateral CA is an approximation by design (`film_common.glsl:223-234`).
- No workaround for the front camera in the emulator (docs/12 §6).
- Device tests run filtered and on the emulator; no `connectedAndroidTest` (AGENTS.md).
- Guard tests for the removed patent features stay as they are.

## Area VF: Viewfinder frame path and Vulkan

### Read

Read fully:
- `engine/src/viewfinder/viewfinder.cpp`, `viewfinder.h`, `meter.cpp/.h`, `metering.cpp/.h`, `transform.cpp/.h`,
  `camera_calib.cpp/.h`, `frame_diag.h`
- `engine/src/core/viewfinder_api.cpp`, `engine.cpp`, `api_util.h`
- `engine/src/vk/context.cpp/.h`, `resources.cpp/.h`, `compute_smoke.cpp/.h`
- `engine/src/film/view_bokeh.cpp/.h`, `engine/src/film/film_extras.cpp`
- `engine/shaders/viewfinder.frag`, `viewfinder.vert`, `meter.frag`, `vfbokeh_common.glsl`, `vfbokeh_prep/layer/down/conv/comp/norm.frag`
- `engine/src/util/trace.h`, `activity.h`
- `docs/38-viewfinder-latency.md` (all rounds), `docs/32-viewfinder-speed-battery.md`, `docs/07-live-preview.md`,
  `docs/08-performance-review.md` §4–§9

### Not read

- `engine/include/nlg/nlg.h`: only the viewfinder part (lines 30–200).
- `engine/src/film/film_pass.cpp`: only `update`, `set_module_inputs`, `set_camera_correction` (the per-frame calls).
- `engine/shaders/film.frag` / `film_common.glsl`: only the output line and the sRGB helpers (grep).
- `modules/scene_optics/*`: only the header comments of `module.yaml` and `stage.glsl`. The prepasses (halation,
  adjacency, scene optics) belong to other auditors.
- Kotlin: only the parts of `ViewfinderController.kt`, `ViewfinderDepth.kt`, `QualityGovernor.kt` and `Viewfinder.kt`
  that call the engine. `engine/src/jni/jni.cpp` not read.
- Nothing was built or run. All speed numbers are from the docs or are estimates.

### What happens per frame (summary)

CPU, all under `mutex_` on the thread `nlg-preview`:
1. `wait_frame_locked(0)`, import lookup by buffer pointer (cache of at most 12, one descriptor set per import).
2. Copy of the settings, `FilmPass::update` (UBO pack + memcpy) two times, three times with a crossfade.
3. Record one command buffer, `vkAcquireNextImageKHR` (1 s timeout), submit, present, then
   `vkWaitForFences` (1 s timeout). The fence wait is the block of the frame path (documented decision, docs/38 stage 2).
4. Meter readback: 64 × 48 half floats to float, `grid_meter`, copy of the grid for the calibration.

GPU passes per frame (HQ on, no bokeh): meter grid (RGBA16F 64 × 48, plus copy to a buffer), optional detect image
(RGBA8, 320 px long side, plus copy), the prepasses of the modules, then one film pass into the swapchain image
(RGBA8 UNORM, sRGB encoded in the shader). With bokeh: 1 prep + per blurred layer (up to 8) 1 layer pass + 0…n
halvings + 1 convolution (2 targets) + 1 composite (2 targets) + 1 final pass, all RGBA16F. That is about 26–35
extra render passes.

Swapchain: MAILBOX if offered, else FIFO; `max(minImageCount, 3)` images; pre-transform always identity;
colour space of the first RGBA8 UNORM format (only sRGB, because `VK_EXT_swapchain_colorspace` is not enabled).
Own `VkDevice` for the viewfinder, so `queue_mutex` and `vkDeviceWaitIdle` do not touch the development.

### Findings

#### VF-01 A new surface size probably never reaches the swapchain (quality levels L2/L3)
- **Where:** `engine/src/viewfinder/viewfinder.cpp:L1108-L1118`, `L1277-L1281` (only places that rebuild the
  swapchain); `feature/viewfinder/.../ViewfinderController.kt:L836-L846` (`setFixedSize`), `L1000-L1005`
  (`surfaceChanged` only stores the size).
- **Kind:** bug
- **Priority:** must
- **Confidence:** likely (the engine side is verified; the behaviour of the Android Vulkan loader is from memory and
  must be checked on a device)
- **What this is:** The quality control shrinks the surface with `SurfaceHolder.setFixedSize` (L2 = 0.75, L3 = 0.5).
  The engine rebuilds the swapchain only when acquire or present return `OUT_OF_DATE` or `SUBOPTIMAL`.
- **Problem:** On Android the loader fixes the buffer size at swapchain creation and sets the scaling mode
  "scale to window". A size change of the window then gives neither `OUT_OF_DATE` nor `SUBOPTIMAL` (`SUBOPTIMAL`
  is only for a transform mismatch). Case: device gets warm, level goes L1 → L2. The app calls `setFixedSize`, the
  engine keeps the old extent and renders the full pixel count. L2 and L3 then save nothing (L3 only by halation
  off), and "Level change … rebuilds the swapchain" in docs/38 §13 would be wrong. The engine has no call that tells
  it the new size.
- **Fix:** In `Viewfinder::frame`, before the import, compare `ANativeWindow_getWidth/Height(window_)` with
  `extent_`. If they differ, call `create_swapchain` (it already handles the old one) and continue with the new
  extent. Keep the `OUT_OF_DATE` path. No Kotlin change.
- **Verify:** First check if the finding is real: on the emulator force level L2 and look for a second
  "Swapchain: … images" log line and for `surface_width` in the stats. If the line already appears, close this
  finding. Else add an instrumented check next to `viewfinder_without_hq_skips_extras_and_ca`
  (`engine/tests/test_film_pass.cpp`) is not possible without a window, so add it to the Kotlin device test that
  reads `Viewfinder.stats().surfaceWidth` after `setFixedSize`.
- **Depends on / conflicts with:** VF-03 (same place in the code).
- **If we skip it:** The thermal ladder may be without effect below L1 and nobody notices.

#### VF-02 A lost Vulkan device is never detected; the viewfinder stays black until the app restarts
- **Where:** `engine/src/viewfinder/viewfinder.cpp:L1195-L1208` (submit), `L1226-L1238` (fence),
  `L825-L832`, `L1108-L1118`; `engine/src/vk/context.h:L36-L40` (`lost` is only set by `OneShot`);
  `ViewfinderController.kt:L54`, `L938` (the error text only goes to `lastError`).
- **Kind:** bug
- **Priority:** should
- **Confidence:** verified (no code path reacts to `VK_ERROR_DEVICE_LOST`; how often a driver loses the device is
  not known)
- **What this is:** `frame()` reports every Vulkan error as text. The Kotlin controller owns one `Viewfinder` for
  its whole life.
- **Problem:** Case: the GPU driver resets (`VK_ERROR_DEVICE_LOST`). If the fence wait returns it, the code treats
  it like a timeout: `in_flight_` stays true, every later frame returns "GPU busy", `detach` leaks the swapchain.
  If submit returns it, every frame rebuilds the swapchain (with `vkDeviceWaitIdle`) and fails again. The user sees a
  frozen or black viewfinder with no hint. Only a process restart helps.
- **Fix:** In `frame()`, when submit, fence wait, acquire or present return `VK_ERROR_DEVICE_LOST`, set
  `ctx_.lost = true` and return a fixed error text (for example "device lost"). At the top of `frame()` return that
  error at once when `ctx_.lost` is set (no swapchain work). In `ViewfinderController`, on this error close the
  `Viewfinder`, create a new one, attach the surface and set the film again (same steps as at start). Limit to one
  retry per 5 s.
- **Verify:** New native test in `engine/tests/test_viewfinder.cpp`: set `ctx.lost = true`, call `frame()` with a
  dummy buffer, expect the fixed error and no Vulkan call (no crash without a surface). Kotlin unit test for the
  retry rule.
- **Depends on / conflicts with:** VF-12.
- **If we skip it:** A rare GPU reset ends the camera session with a dead screen.

#### VF-03 Swapchain is rebuilt on every frame when the display transform is not identity
- **Where:** `engine/src/viewfinder/viewfinder.cpp:L324-L327` (pre-transform), `L1277-L1278` (rebuild on
  `SUBOPTIMAL`), `L1110`.
- **Kind:** bug
- **Priority:** should
- **Confidence:** likely (code verified; needs a large-screen device or emulator profile to confirm)
- **What this is:** The swapchain always uses the identity pre-transform. A present that returns `VK_SUBOPTIMAL_KHR`
  triggers `create_swapchain`.
- **Problem:** On Android the present returns `SUBOPTIMAL` on every frame while the pre-transform differs from the
  current transform. The manifest locks portrait, but with `targetSdk` 37 the system ignores this lock on screens of
  600 dp and wider (tablet, unfolded foldable). Case: such a device in landscape. Every frame then runs
  `create_swapchain`: new swapchain, `vkDeviceWaitIdle`, new image views and framebuffers. The stutter line would
  show "swapchain rebuilt" on every frame.
- **Fix:** At `L1277` rebuild only on `OUT_OF_DATE`, or on `SUBOPTIMAL` when the size differs (VF-01 check). Remember
  that a rebuild did not remove `SUBOPTIMAL` (compare `caps.currentTransform` with the chosen pre-transform in
  `create_swapchain`, store a flag `transform_mismatch_`) and then ignore `SUBOPTIMAL`. The compositor rotates; that
  is the documented choice for phones.
- **Verify:** Emulator with a tablet profile in landscape: count "Swapchain:" log lines per second (expected: one at
  start). Phone in portrait: unchanged.
- **Depends on / conflicts with:** VF-01.
- **If we skip it:** Tablets and foldables get a viewfinder that rebuilds its swapchain 30 times per second.

#### VF-04 Detect image is drawn 10 times per second, the depth model takes about 2
- **Where:** `engine/src/viewfinder/viewfinder.cpp:L961-L965`; `engine/src/viewfinder/meter.cpp:L141-L163`;
  `ViewfinderController.kt:L396`, `L1137` (`DEPTH_HZ = 10.0`); `ViewfinderDepth.kt:L66-L72`.
- **Kind:** speed
- **Priority:** should
- **Confidence:** verified (counts); needs measurement (ms and mW)
- **What this is:** While bokeh or a depth module is on, the viewfinder draws a 320 px RGB image for the depth model
  at `detect_hz_`, copies it to a buffer and converts it to RGB on the frame thread.
- **Problem:** One depth estimate takes about 550 ms (comment in `ViewfinderDepth.kt:L45`), so the app takes about
  2 images per second. The engine draws 10. Eight of ten are wasted: each is one more render pass, one image copy,
  and a CPU loop over 76 800 pixels in `FrameMeter::read` under `mutex_`.
- **Fix:** Draw on demand. Add `std::atomic<bool> detect_wanted_` to `Viewfinder`. `take_detect_frame` sets it when
  it returns no image (and always after it returned one, for the next round). In `frame()` replace the rate test by
  `detect_hz_ > 0 && detect_wanted_.exchange(false)`. Keep `set_detect_rate` as the on/off switch. The image is then
  at most one frame old when the model starts.
- **Verify:** Log line "Time per frame … GPU meter grid" with a depth module on, before and after
  (`engine/src/viewfinder/viewfinder.cpp:L1344`). Count of detect passes per second with a counter in the 5 s line.
- **Depends on / conflicts with:** VF-05.
- **If we skip it:** Bokeh and haze in the viewfinder pay for five times more detect passes than they use.

#### VF-05 Detect image is 320 px, made with one bilinear tap, for a 518 px depth model
- **Where:** `engine/src/viewfinder/meter.h:L28` (`kDetectSize = 320`); `meter.cpp:L55-L59`, `L142-L151` (detect pass
  uses `viewfinder.frag`); `engine/shaders/viewfinder.frag:L10`; `core/models/.../ModelStore.kt:L156` (model input
  518 × 518).
- **Kind:** quality
- **Priority:** should
- **Confidence:** verified (code); the visible gain in the depth edges needs a look on the device
- **What this is:** The image for the depth model is the camera buffer scaled down to 320 px on the long side with
  the pass-through shader.
- **Problem:** Case: camera buffer 1920 × 1440 → 320 × 240, factor 6. One bilinear tap reads 2 × 2 of 6 × 6 texels,
  so the image aliases (fine structures flicker from frame to frame). Then the app scales it up to 518 px for the
  model. The depth edges that drive the viewfinder bokeh and the haze modules are coarser and noisier than the model
  allows.
- **Fix:** Set `kDetectSize` and `Viewfinder.DETECT_SIZE` to 518. Give the detect pass its own small fragment shader
  with a 4 × 4 box like `meter.frag` (16 taps, in the encoded values, no linearisation), with `cell = 1/size` in the
  push constants that `FrameMeter::record` already sends. With VF-04 the pass runs about 2 times per second, so the
  cost is not relevant.
- **Verify:** Emulator: dump the detect image of a test chart with fine lines before and after. Device: depth map of
  a scene with a fence or hair, edges before and after.
- **Depends on / conflicts with:** VF-04 (do VF-04 first, then the larger image costs nothing).
- **If we skip it:** The viewfinder depth stays more blurred and less stable than the model can deliver.

#### VF-06 The display rate is not tied to the 30 or 15 fps content
- **Where:** `engine/src/viewfinder/viewfinder.cpp:L170-L259` (`attach`), `L297-L437` (`create_swapchain`); no call
  of `ANativeWindow_setFrameRate` or `Surface.setFrameRate` in the repository (grep).
- **Kind:** speed
- **Priority:** should
- **Confidence:** needs measurement
- **What this is:** docs/32 §4.1 plans to tell the system the content rate so that the LTPO panel can run at 30 Hz.
  It names this as one of the biggest battery items. The code does not do it.
- **Problem:** Case: viewfinder open for minutes at 30 fps, MAILBOX. Without a vote the system chooses the panel
  rate from heuristics and from the other layers; it may stay at 60 or 120 Hz. That costs display and compositor
  power for frames that do not exist.
- **Fix:** In `attach()` after the surface is created call `ANativeWindow_setFrameRate(window_, 30.0f,
  ANATIVEWINDOW_FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)` (API 30; `minSdk` is 29, so guard with
  `__builtin_available` or `android_get_device_api_level()`). Add `Viewfinder::set_content_rate(float fps)` and call
  it from `ViewfinderController` where it calls `camera?.setFrameRate(fps)` (`L885`).
- **Verify:** `adb shell dumpsys SurfaceFlinger` (active refresh rate) and the battery current over 60 s as in
  docs/38 §12 (FIFO/MAILBOX comparison), before and after.
- **Depends on / conflicts with:** none
- **If we skip it:** The panel may run at up to four times the needed rate while the viewfinder is open.

#### VF-07 During a photo development the whole viewfinder image updates only every third frame when scene optics are on
- **Where:** `engine/src/viewfinder/viewfinder.cpp:L36-L37`, `L1044-L1056`; `modules/scene_optics/module.yaml:L1-L4`
  ("The hook scene.source replaces the scene light with its result").
- **Kind:** quality
- **Priority:** should
- **Confidence:** likely (I did not read the scene optics prepass; the hook text and the skip logic are verified)
- **What this is:** While a photo develops, the prepasses run only on every third frame; the frames in between reuse
  the old results (docs/38 round 2, measured decision for halation and adjacency).
- **Problem:** For halation and adjacency the old result is a soft overlay, which is fine. But the scene optics
  prepass (bloom, light sources, lateral CA with HQ on, bokeh) replaces the scene light of the film pass. Case: HQ
  preview on, a film with bloom, user takes a photo and pans. For the 4 s of the development the viewfinder draws
  30 full film passes per second but shows each camera image three times: 10 fps motion at the cost of 30.
- **Fix:** Split the skip by kind. In `FilmExtras::record` add a parameter `light` (true = reduced). When it is
  true, still record every prepass whose module replaces the scene (`scene_optics`; add a virtual
  `Prepass::replaces_scene()`), and skip only the others. Simplest alternative with the same picture as today and
  less GPU: on the frames in between, skip the film pass and the present as well (return like the `kEvFilmWait`
  path) when a scene-replacing prepass is enabled.
- **Verify:** `engine/tests/test_film_pass.cpp`: new test with a dummy development scope (`activity::DevelopScope`)
  that counts recorded scene optics passes over 6 frames. Device: pan during a development with HQ on.
- **Depends on / conflicts with:** owner of `film_extras.cpp` / `scene_optics`.
- **If we skip it:** With HQ on, the viewfinder judders at 10 fps during every development although it renders 30.

#### VF-08 Bokeh layers are rebuilt on the frame thread with two blocking uploads
- **Where:** `engine/src/film/view_bokeh.cpp:L241-L243` (range steps), `L268-L357` (rebuild: 27 CPU kernels, images,
  `vk::upload_image` twice), `L359-L421`.
- **Kind:** speed
- **Priority:** should
- **Confidence:** needs measurement (the hitch length), verified (the work runs inside `frame()` under `mutex_`)
- **What this is:** When the reach of the blur leaves its 25 % step (hysteresis 0.6…1.0), or the lens or the size
  changes, `prepare_impl` destroys and recreates all layers, computes 27 kernels with `develop::bokeh_kernel`, and
  uploads kernels and depth with two `OneShot` jobs that each wait for the GPU.
- **Problem:** Case: bokeh on, the user moves from a near subject to a far scene. Each depth estimate (about 2 per
  second) changes min/max depth, so the reach crosses steps often. Each crossing costs one long frame (log line
  "Layers renewed"). The depth-only path already avoids the wait; the rebuild path does not.
- **Fix:** (1) Upload kernels and the first depth like the depth-only path: write into host buffers in
  `prepare_impl`, copy in `record()` in the command buffer of the frame (a second staging buffer `kernel_staging_`
  and a flag `kernels_dirty_`; images created with `TRANSFER_DST`, first transition from `UNDEFINED`). (2) Keep the
  layer images when only the kernels change: they depend on `width`, `height` and the layer factors; recreate a
  layer only when its factor changes. (3) Widen the hysteresis lower bound from 0.6 to 0.4 so that the range moves
  less often.
- **Verify:** Count "Layers renewed" lines and the longest frame in the 5 s line while walking the focus from near
  to far, before and after. `engine/tests/test_bokeh.cpp` must stay green.
- **Depends on / conflicts with:** VF-10 (same dirty-flag logic).
- **If we skip it:** The viewfinder bokeh stutters whenever the depth range of the scene changes.

#### VF-09 Final bokeh pass reads the ¼ sums with the wrong scale when the size is not a multiple of 4
- **Where:** `engine/shaders/vfbokeh_norm.frag:L23-L36`; `engine/src/film/view_bokeh.cpp:L371-L372` (sums are
  `ceil(w/4)`).
- **Kind:** bug
- **Priority:** nice
- **Confidence:** verified
- **What this is:** `vfbokeh_norm` maps an output pixel to the sums with `q = px / size`. The sums have
  `ceil(size/4)` texels, and the passes that fill them (`vfbokeh_prep`, `vfbokeh_comp`) use exactly 4 output pixels
  per texel.
- **Problem:** Case: surface width 810 (1080 × 0.75 at level L2). Sums are 203 texels wide and cover 812 pixels.
  `q` stretches 810 pixels over 203 texels, so at the right edge the blurred layers sit 2 output pixels off against
  the sharp plane and the depth test. Same in y. Visible as a thin halo at sharp/blurred edges near the right and
  bottom border.
- **Fix:** In `vfbokeh_norm.frag` use `vec2 q = px / (p.lens.z * vec2(textureSize(back_c, 0)));` (`p.lens.z` is
  already `kMinFactor` in the push constants of the final pass, `view_bokeh.cpp:L496`).
- **Verify:** `engine/tests/test_bokeh.cpp`: run the viewfinder bokeh at 810 × 1082 with a depth step at the right
  border and compare the edge position with the 808 × 1080 run.
- **Depends on / conflicts with:** none
- **If we skip it:** Up to 3 px misregistration of the blur at two borders on sizes like 810 px.

#### VF-10 A new bokeh depth is lost when the frame is recorded but not submitted
- **Where:** `engine/src/film/view_bokeh.cpp:L197-L198`, `L253-L265`, `L457-L465`;
  `engine/src/viewfinder/viewfinder.cpp:L1018-L1027` (`undo_recorded`), `L1110-L1118`.
- **Kind:** bug
- **Priority:** nice
- **Confidence:** verified
- **What this is:** `prepare` writes a new depth into a staging buffer and sets `depth_dirty_`; `record` adds the
  copy to the command buffer and clears the flag.
- **Problem:** Case: the frame fails after `record` (acquire returns `OUT_OF_DATE`, or a ghost image error). The
  command buffer is never submitted, but `depth_dirty_` is already false and `generation_` is already taken over.
  The depth image keeps the old depth until the next estimate (about 0.5 s; longer if bokeh settings do not change).
  `undo_recorded` resets the prepasses but not this flag.
- **Fix:** Add `void ViewBokeh::invalidate() { if (staged_) depth_dirty_ = true; }` with a `staged_` flag that is
  set when the staging buffer holds a valid depth for the current `depth_` size, and call it from the scene optics
  `invalidate()` path (or directly in `undo_recorded` via `view_bokeh_`).
- **Verify:** `engine/tests/test_bokeh.cpp`: `prepare` with a new depth, `record` into a command buffer that is
  thrown away, `invalidate`, `record` again and submit; read the depth image back.
- **Depends on / conflicts with:** VF-08.
- **If we skip it:** Rare half-second of bokeh with stale depth after a swapchain rebuild.

#### VF-11 Destroying the viewfinder while the GPU hangs frees objects the GPU still uses
- **Where:** `engine/src/viewfinder/viewfinder.cpp:L138-L151` (`~Viewfinder`), `L454-L460`, `L492-L506`;
  `engine/src/core/viewfinder_api.cpp:L127-L132`.
- **Kind:** bug
- **Priority:** nice
- **Confidence:** verified (code path); the hang itself is rare
- **What this is:** If the last frame does not finish within 1 s, `detach_locked` abandons swapchain, fence and
  command pool on purpose. `set_film` also leaks in this state.
- **Problem:** The destructor does not follow that rule. After `detach()` it runs `clear_imports()`,
  `clear_pipelines()`, destroys the render pass and descriptor pool, then the members `film_`, `extras_`, `meter_`,
  `view_bokeh_` are destroyed, and `nlg_viewfinder_destroy` calls `vkDestroyDevice`. Case: GPU stuck, user leaves
  the camera screen → objects in use by the pending command buffer are destroyed → undefined behaviour in the driver
  (crash on some drivers).
- **Fix:** In `~Viewfinder`, after `detach()`, test `gpu_idle_locked()`. If false, set `ctx_.hung = true` (the field
  is `mutable` and `destroy_context`, `destroy_image`, `destroy_buffer`, `~ViewBokeh` already honour it), release
  the `unique_ptr` members without destroying them, and return before `clear_imports()`.
- **Verify:** Code review; a native test cannot make the GPU hang. Run `engine/tests/test_film_pass.cpp` tests that
  create a `Viewfinder` (L1009, L1181) to see that the normal path still frees everything.
- **Depends on / conflicts with:** VF-02.
- **If we skip it:** A GPU hang can turn into a crash when the user leaves the viewfinder.

#### VF-12 Meter grid is drawn and read back on every frame
- **Where:** `engine/src/viewfinder/viewfinder.cpp:L960-L977`, `L1263-L1276`; `engine/src/viewfinder/meter.cpp:L99-L129`,
  `L155-L179`; `viewfinder.cpp:L1487-L1494` (`calib_store` copies the grid per frame).
- **Kind:** speed
- **Priority:** nice
- **Confidence:** needs measurement (docs/38 §13 gives 1.0 ms GPU of about 31 ms per frame on the Pixel)
- **What this is:** Each frame draws the 64 × 48 grid (16 taps per cell), copies it to a buffer, converts 12 288
  half floats on the CPU, runs `grid_meter` and, while the calibration is on, copies the RGB grid into a deque.
- **Problem:** The lift is smoothed with 0.3 s and the calibration curve with 0.7 s; the main thread polls
  `meter()` every 500 ms. docs/32 §4.2 planned "every third frame"; it was not done. Cost: one small render pass
  plus a copy per frame (about 3 % of the GPU time by the docs) and one vector allocation per frame in `calib_store`.
- **Fix:** Meter on every second frame (`stats_.frames & 1`), always on the first frame after `calib_reset` and
  after a meter error. `lift_.update` already takes the real `dt`. In `calib_store` reuse the vector popped from
  the front of the deque instead of allocating. Do not go to every third frame without checking the calibration:
  the raw grid matches by exact timestamp, so half of the raw grids will find no partner.
- **Verify:** "Time per frame … GPU meter grid" in the 5 s log line; `engine/tests/test_metering.cpp` and
  `test_camera_calib.cpp` stay green; count "camera calibration" debug lines per minute before and after.
- **Depends on / conflicts with:** none
- **If we skip it:** About 1 ms GPU per frame stays spent on a value that changes slowly.

#### VF-13 `FilmPass::update` runs twice per frame, and one module input is looked up by name per frame
- **Where:** `engine/src/viewfinder/viewfinder.cpp:L1005-L1012`, `L1152-L1153`, `L1167-L1168`;
  `engine/src/film/film_pass.cpp:L423-L445`, `L547-L637`.
- **Kind:** speed
- **Priority:** nice
- **Confidence:** needs measurement (whole CPU part is 1.5 ms per frame by docs/38 §13)
- **What this is:** The viewfinder packs the whole UBO before the prepasses and again before the film draw, because
  the prepasses bind intermediate images. `set_module_inputs("multi_exposure", "image_px", …)` runs every frame and
  does `strcmp` over the module table and the input table.
- **Problem:** `update` computes three `pow`, the push tables and `pack_modules` for all modules, then copies the
  UBO. Twice per frame, four times during a crossfade. The size input only changes when the swapchain changes.
- **Fix:** Set `image_px` only when `extent_` changed or the film is new (remember the last extent per film in
  `Viewfinder`). For the second `update`: keep it (it is needed for correctness) unless the owner of
  `film_pass.cpp` adds a cheap "bindings only" refresh; report to that auditor.
- **Verify:** `cpu_record` in the "Time per frame: CPU" log line before and after.
- **Depends on / conflicts with:** owner of `film_pass.cpp`.
- **If we skip it:** A few tenths of a millisecond of CPU per frame.

#### VF-14 Viewfinder output is written to 8 bit without dither
- **Where:** `engine/shaders/film.frag:L21`; `engine/src/viewfinder/viewfinder.cpp:L313-L316` (RGBA8 UNORM),
  `L999-L1002` (grain is off in the viewfinder by `viewfinder_set`).
- **Kind:** quality
- **Priority:** nice
- **Confidence:** likely (not seen on a device; the input is 8 bit too, so the input steps dominate in lifted shadows)
- **What this is:** The film pass encodes sRGB in the shader and writes to an 8 bit swapchain image. The photo path
  dithers (`DitherRow`, docs/32 §14); the viewfinder does not, and its grain is off.
- **Problem:** Case: clear sky or a wall with a film whose curve is flat in that range. The bilinear camera
  sampling and the prepasses give smooth float values; the 8 bit write makes bands that the photo does not have.
- **Fix:** In `film.frag`, when `f.expo.w > 0.5` (viewfinder), add a ±0.5/255 ordered or hash dither after
  `linear_to_srgb` (one hash of `gl_FragCoord.xy`, no texture). The photo path is not touched, so no lab change;
  the parity tests use `encode_srgb = false`.
- **Verify:** `film_shader_matches_lab_preview` stays green (linear output). Screenshot of a grey ramp in the
  viewfinder before and after.
- **Depends on / conflicts with:** owner of `film.frag`.
- **If we skip it:** Possible light banding in smooth areas of the viewfinder only.

#### VF-15 Viewfinder shows sRGB only; a Display P3 photo can hold colours the viewfinder cannot show
- **Where:** `engine/src/vk/context.cpp:L102-L108` (instance extensions), `engine/src/viewfinder/viewfinder.cpp:L313-L316`,
  `L351-L352`; `core/settings/.../AppSettings.kt:L29`, `L198` (`OutputColorSpace.DISPLAY_P3`).
- **Kind:** quality
- **Priority:** nice
- **Confidence:** verified (code); visible size of the difference not measured
- **What this is:** docs/07 §2 says the viewfinder outputs Display P3 where available. The code does not enable
  `VK_EXT_swapchain_colorspace`, so the surface offers only `SRGB_NONLINEAR`.
- **Problem:** Case: output colour space set to Display P3, a saturated film (red stage light). The photo keeps
  colours outside sRGB; the viewfinder clips them to sRGB. Viewfinder and photo differ in exactly the colours the
  user chose P3 for.
- **Fix:** Enable `VK_EXT_swapchain_colorspace` when the instance offers it; in `create_swapchain` prefer
  `{R8G8B8A8_UNORM, DISPLAY_P3_NONLINEAR_EXT}` when the app asked for P3 (new `Viewfinder::set_wide_gamut(bool)`),
  and let the film pass output P3 primaries in that case (matrix after the B table; this part belongs to the owner
  of the film pass and the lab preview, change both together). Only worth doing together with the film owner.
- **Verify:** Lab/engine parity for the P3 output matrix; device photo and viewfinder screenshot of a saturated red.
- **Depends on / conflicts with:** owner of `film_pass.cpp` and the lab preview.
- **If we skip it:** P3 users see a slightly less saturated viewfinder than the photo.

#### VF-16 The frame path, the meter and the viewfinder bokeh have almost no native tests
- **Where:** `engine/tests/test_viewfinder.cpp` (5 tests, only `fill_transform`); `engine/tests/test_metering.cpp`,
  `test_frame_diag.cpp`, `test_camera_calib.cpp` (pure logic); no test names `FrameMeter`; `ViewBokeh` only appears
  in `test_bokeh.cpp`.
- **Kind:** missing test
- **Priority:** should
- **Confidence:** verified (grep)
- **What this is:** The pure helpers are tested. The Vulkan parts of my area are not.
- **Problem:** Three rules can break without a failing test: (1) "the viewfinder meter equals the grid of the
  development" (`meter.frag` 4 × 4 samples against `develop::luma_grid` box mean; the photo brightness depends on
  it); (2) the import cache rules (12 entries, ghost image makes room, clear on camera start); (3) the error paths
  of `frame()` (`undo_recorded`, null buffer, no surface).
- **Fix:** Add to `engine/tests/test_viewfinder.cpp`: (a) `meter_grid_matches_luma_grid`: render a known sRGB test
  image through `FrameMeter::record`/`read` with an offscreen command buffer (the class needs only a set layout and
  a set with a sampler) and compare with `develop::luma_grid` of the same image, tolerance 1 %. (b)
  `frame_without_surface_fails_cleanly`: `Viewfinder vf(ctx); vf.frame(nullptr …)` and with a buffer but no
  `attach`. (c) For VF-09 and VF-10 the tests named there.
- **Verify:** `bash engine/run_tests.sh viewfinder` on the emulator.
- **Depends on / conflicts with:** none
- **If we skip it:** A change in the meter shader can shift the brightness of every photo unnoticed.

#### VF-17 Small leftovers in `viewfinder.cpp`
- **Where:** `engine/src/viewfinder/viewfinder.cpp:L36-L37` (the comment of `kFilmWaitNs` sits behind
  `kExtrasEveryDeveloping`), `L822` (null buffer reports "no display surface"), `L1287` (German log text
  "Langer Frame"), `L1323-L1325` (function-static window counters shared by all `Viewfinder` objects),
  `L1202-L1205` (`vkCreateSemaphore` result not checked; on failure the next acquire gets a null semaphore and a
  null fence, which is invalid); `engine/src/viewfinder/viewfinder.h:L127` and docs comments still fine.
- **Kind:** lean
- **Priority:** nice
- **Confidence:** verified
- **What this is:** Comment, message and state leftovers.
- **Problem:** The misplaced comment gives `kExtrasEveryDeveloping` the meaning of `kFilmWaitNs`. The static
  counters mix the 5 s statistics of two viewfinders (tests create several). The unchecked semaphore turns an
  out-of-memory after a failed submit into invalid Vulkan use.
- **Fix:** Move the comment to `L35`. Message "no camera buffer". English log text "Long frame". Make the four
  window values members of `Timing`. After `vkCreateSemaphore` at `L1205`, on failure set `acquired_ =
  VK_NULL_HANDLE` and let `frame()` return an error at the top when `acquired_` is null (try to create it again
  there).
- **Verify:** Build; `bash engine/run_tests.sh viewfinder frame_diag`.
- **Depends on / conflicts with:** none
- **If we skip it:** Misleading comment and log text; one unlikely invalid call.

### Known decisions I did not report

- `frame()` waits for its fence on every frame and holds `mutex_` meanwhile (docs/38 stage 2 deferred by the user).
- MAILBOX with at least 3 images; `debug.nlg.present=fifo|fifo2` switch (docs/38 §12, measured).
- Level change rebuilds the swapchain with `vkDeviceWaitIdle` instead of scaling inside (docs/38 §13 "Open").
- Prepasses only every third frame during a development for halation and adjacency (docs/38 round 2); VF-07 is only
  about the scene-replacing prepass.
- Halation in the viewfinder at ¼ of the pixels and every second frame (docs/32 §12).
- Film pipeline per camera format compiled in the background; black start up to 6 s; previous image held up to 0.5 s
  (docs/38, 18.11.).
- Prepass pipelines of a new camera format still created on the draw thread (docs/38 "Open", 0.8 s stutter).
- Crossfade draws up to 4 frames twice (docs/38 "Open").
- Viewfinder bokeh: 4 layers per side, ¼ resolution, hard layer assignment, kernel radius at most 4 (docs/35 §5.2,
  docs/39 §17.6); bokeh bands (round 9, low priority).
- Objects are leaked on purpose when the GPU hangs (`abandon_locked`, `forget_swapchain`, `set_film`).
- Identity pre-transform for the portrait-locked phone (compositor rotates); VF-03 is only about the rebuild loop.
- Camera calibration colour only (`kApply = true`), 12 bins, limits and time constants (docs/22 §6.1).
- Lift limits (`kMaxShownEv = 3`, target 0.18) and the 8 bit camera input as the cause of shadow noise (docs/22 §6).
- Acquire of the camera image with old layout `UNDEFINED` from the foreign queue family and no release barrier
  (common practice for AHardwareBuffer imports).
- Swapchain format fallback `formats[0]` and `encode_srgb` fixed at `set_film`: wrong only on a surface without
  RGBA8 UNORM, which Android does not have.
- Own `VkDevice` for the viewfinder; `queue_mutex` per device (docs/38 §13 item C).
- `compute_smoke` creates its pipeline without the pipeline cache (self-test, runs once).
- Swappy / present timing from docs/07 is not implemented; MAILBOX replaced that plan.

## Area FILM: Film pass, tables, pack loader

### Read

Read fully:

- `engine/shaders/film.frag`, `film_common.glsl`, `gauss_blur.glsl`, `adj_blur.frag`
- `engine/shaders/gen/module_decls.glsl`, `gen/module_uniforms.glsl`
- `engine/src/film/film_pass.h/.cpp`, `tables.h/.cpp`, `pack.h/.cpp`, `pack_key.h`, `bake_cache.h`
- `engine/src/film/module.h`, `module_bake.h/.cpp`, `passes.h/.cpp`, `prepass.h`, `tile_blur_prepass.h/.cpp`
- `engine/src/film/film_extras.h/.cpp`, `creative.h/.cpp`, `hue.h`, `film_settings_convert.h`, `gen/module_uniforms.h`
- `engine/src/util/dither.h`, `mat3.h`
- `modules/halation/prepass/*`, `modules/halation/engine.cpp`, `modules/adjacency/prepass/*`
- docs/08, docs/11, docs/20, docs/27, docs/46 §5 and §8

Skimmed (outline and the parts that my files call):

- `engine/shaders/gen/module_hooks.glsl` (owned by another auditor): dispatchers, chains, halation, adjacency and grain hooks
- `film_settings_fields.h` (first 60 lines), `gen/module_registry.cpp` (symbols only)
- `core/viewfinder_api.cpp` L20–130, `core/developer_api.cpp` (exception guard only), `develop/develop.cpp` L40–60 and L395–640
- `viewfinder/viewfinder.cpp` (`set_film` only), `util/json.h/.cpp` (index operators only)
- `engine/tests/test_film_pass.cpp`, `test_preview_tables.cpp` (grep for the cases named below)

### Not read

- `gen/film_settings_params.inc`, `gen/module_ids.h`, the body of `pack_modules`
- `view_bokeh.*`, the other module stages and prepasses (sabattier, scene optics) beyond their call sites
- docs/02, docs/46 §2 in detail, docs/12 except the parts quoted in code comments
- `engine/tests/*` in full, `test_pack.cpp`, `test_bake_cache.cpp`, `fuzz_dng_host.cpp`
- The lab mirrors (`lab/nlglab/*`, `modules/*/lab.py`). Every film model fix below names the lab side but I did not read it.
- Nothing was built, run or measured. All timings below are counts from the code, not measurements.

### Per-pixel cost of the merged pass (overview, from the code)

Texture fetches per output pixel in `film.frag`, counted from the code:

| Case | Fetches |
|---|---|
| Scan film, no reciprocity, no prepass | scene 1 + `a_reach` 1 + `a_lut` 1 + `d_curves` 3 + `b_lut` 1 = 7 |
| Same with reciprocity (typical pack) | 7 + 6 = 13 |
| + halation + adjacency | 15 |
| + print (paper) | + 3 curves + `c_lut` 1 |
| Strength < 100 % | the grey reference runs expose + develop + output again: about + 12 |
| Photo with lateral colour error (worst) | `expose()` runs 3 times: exposure part × 3 (about 24 fetches where 12 are needed) |

Each `a_lut`, `b_lut` and `c_lut` fetch is a trilinear fp16 fetch (8 texels). The prepass source shaders run the exposure chain once more per prepass (see FILM-03).

### Findings

#### FILM-01 Photo development keeps two full-size fp16 copies of the image

- **Where:** `engine/src/film/film_pass.cpp` L736–737 (input image), L761–763 (readback buffer), `OffscreenRenderer` strip loop.
- **Kind:** memory
- **Priority:** should
- **Confidence:** verified (sizes from the code), needs measurement (peak on the device)
- **What this is:** The photo renderer uploads the scene as one RGBA16F image. It renders in strips. It reads the result back into one host buffer.
- **Problem:** Strips only shrink the render target and the tile prepasses. The input image is `w × h × 8` bytes. The readback buffer is `readback_px × 8` bytes, and `readback_px` is the whole image when no region is set. A 50 MP photo needs 400 MB for the input and 400 MB for the readback buffer. A 12 MP photo needs 96 MB + 96 MB. The CPU output (`out.rgba`) and the upload staging buffer come on top. On a phone with a shared memory pool this is the largest block of the development and a likely cause of a low-memory kill at 50 MP.
- **Fix:** Make the readback buffer one strip high. After each strip, copy the strip to the buffer and convert it at once into the final output (RGBA8 or the 16-bit path). This removes 400 MB at 50 MP. The input image must stay whole, because halation and scene optics read global pixels. Keep the full buffer only for the callers that need fp16 output of the whole image.
- **Verify:** `film_shader_tiles_equal_whole` (test_film_pass.cpp L436) must stay green: same bytes with strips and without. Log peak memory of one 50 MP development before and after.
- **Depends on / conflicts with:** Touches the strip loop that the tiling/offscreen auditor may also report on. Conflicts with nothing in the film model.
- **If we skip it:** 50 MP development needs about 0.8 GB of GPU-visible memory plus the CPU copies. It can fail on devices with less free memory than the Pixel.

#### FILM-02 Reciprocity costs six extra dependent fetches per pixel

- **Where:** `engine/shaders/film_common.glsl` L170–178 (`expose_t`), L236–238 (lateral colour path); `modules/halation/prepass/halation_src.frag` L31; `multi_exposure_src.frag` L14; `engine/src/film/film_pass.cpp` L566 (switch).
- **Kind:** speed
- **Priority:** should
- **Confidence:** verified (fetch count), needs measurement (frame time)
- **What this is:** Reciprocity corrects the exposure when the exposure time differs from the test time. The shader reads the `recip` table twice per layer: once at the real time, once at the reference time.
- **Problem:** With reciprocity on, every `expose()` call does 6 extra fetches (3 layers × 2). In the normal pass `log_t` and `f.recip.w` are uniforms. So the correction `recip.y × (ft − fr)` is a function of `log_h` only, per layer. The shader still computes it from two table reads per layer. The viewfinder pays 6 fetches per pixel at 30 fps. The photo path with lateral colour error calls `expose()` three times and uses one component of each result: 18 reciprocity fetches where 3 are enough. `halation_src.frag` needs only the red layer but all three layers run.
- **Fix:** Build one small delta table on the CPU when the settings change: `delta[layer][i] = recip.y × (F(h_i − log_t) − F(h_i − ref)) × LOG10_2` over the `log_h` range. One fetch per layer replaces two. Use 512 entries per layer, R16F, like `recip`. Keep the two-fetch path for `multi_exposure_src.frag`, which passes its own `log_t`. In the lateral colour path, add an `expose_layer(l)` that computes only the layer that is used. The lab must apply the same table sampling, or the parity thresholds must be re-checked, because one linear interpolation replaces the difference of two.
- **Verify:** Parity tests with a reciprocity pack (docs/12 §6 ΔE2000 limits). `test_film_pass.cpp` reciprocity cases (L1361 ff.). Measure viewfinder frame time with a long exposure time on the Pixel, before and after.
- **Depends on / conflicts with:** Film model change: lab and engine together. Overlaps with the module auditor where hooks call `expose()`.
- **If we skip it:** The typical viewfinder pixel keeps 13 fetches instead of 10. The 50 MP photo with lateral colour error keeps about twice the needed exposure work.

#### FILM-03 The exposure chain runs again for every prepass, and the film pass recomputes it

- **Where:** `modules/adjacency/prepass/adjacency_src.frag` L15, the sabattier source shaders, `modules/halation/prepass/halation_src.frag`; `engine/src/film/tile_blur_prepass.cpp` L148–180 and L228–238; `engine/shaders/film.frag` main.
- **Kind:** speed
- **Priority:** should
- **Confidence:** verified (structure), needs measurement (time)
- **What this is:** Adjacency and the Sabattier effects need a blurred density image. A source shader computes the density per pixel (scene → exposure → develop), then two blur passes run. The film pass then reads the blurred image.
- **Problem:** The blur writes back into the same image that held the sharp density. So the film pass computes scene → exposure → develop a second time for every pixel. With halation on, the halation source runs the chain a third time (at reduced size). A photo with adjacency therefore pays the costly front half of the film model about twice per pixel, including the trilinear `a_lut` fetch and the reciprocity fetches.
- **Fix:** Keep the sharp density in a third strip-size image (or let the vertical blur pass write to a second attachment that carries the centre texel through). The film pass then reads the sharp density with one fetch and skips the front half when a tile prepass is active. Cost: one more RGBA16F strip image (at 4096 × 1024 strip: 32 MB). Precision: fp16 holds density to about 5·10⁻⁴ near D = 1; check that against the parity limits first. Photo only; the viewfinder path does not need it if adjacency is off there.
- **Verify:** Parity and `film_shader_tiles_equal_whole`. Time one 12 MP development with adjacency on, before and after (the stripe timings in `learn_stripes` already exist).
- **Depends on / conflicts with:** Module auditor (generated hooks call the chain). Uses memory that FILM-01 frees.
- **If we skip it:** Development with adjacency or Sabattier stays roughly 1.5–2 × slower per strip than needed.

#### FILM-04 Blur passes compute `exp()` per tap and take one texel per tap

- **Where:** `engine/shaders/gauss_blur.glsl` L7–13; `engine/shaders/adj_blur.frag` L29–33; `modules/halation/prepass/halation_blur.frag`; `modules/halation/prepass/halation.cpp` (downscale factor capped at 4).
- **Kind:** speed
- **Priority:** should
- **Confidence:** verified (loop shape), needs measurement (time)
- **What this is:** The separable Gaussian blur used by halation, adjacency and Sabattier. Radius is ⌊4σ + 0.5⌋ like scipy.
- **Problem:** Every tap calls `exp()` and one `texelFetch`. The weights depend only on σ, a uniform. `adj_blur` runs up to three loops when σ differs per layer. `halation_blur` runs two σ loops per pass. The halation image is at most 4 × smaller, so the tap count grows with the photo size. Example: 50 MP (8660 px wide), halo radius 200 µm of 36 mm → about 48 full pixels, 12 pixels at factor 4, radius 48 taps: 97 taps for the wide Gaussian and about half for the narrow one, per pixel, per pass, each with one `exp()`. At the range limit of 1000 µm the radius is 5 × larger.
- **Fix:** Two steps, in this order. (1) Pair taps with linear filtering: two neighbouring texels become one `texture()` fetch at the weighted position. This halves the fetches and keeps the result equal to within fp16 rounding. Compute the pair weights by the recurrence `w(k+1) = w(k) × g(k)` instead of `exp()` per tap. (2) For halation only, let the downscale factor grow with σ so that σ stays below about 6 small pixels. This changes the result slightly, so `modules/halation/lab.py` must use the same factor rule.
- **Verify:** Step 1: compare the blur output against the present one on the test images (max difference below one fp16 step of the parity tests). Step 2: parity with the lab after the lab mirror. Time the halation prepass at 50 MP.
- **Depends on / conflicts with:** Step 2 is a film model change (lab + engine, `gen_modules.py --check`). The module auditor owns the halation module files.
- **If we skip it:** Halation with a large radius dominates the photo development time at 50 MP. In the viewfinder it costs every second frame.

#### FILM-05 The shader hard-codes table sizes that the pack check leaves open

- **Where:** `engine/src/film/pack.cpp` L468–473 (`check_array_shape`: `a_reach {3,-1,-1}`, `recip {3,-1}`); `engine/shaders/film_common.glsl` L175–176 (`512.0`), the `a_reach` lookup (64 / 192), `tc()` calls with 33 and 1024.
- **Kind:** bug
- **Priority:** should
- **Confidence:** verified (mismatch in the code), likely (no pack in the tree triggers it today)
- **What this is:** The pack loader accepts any positive size for `a_reach` and `recip`. The shader computes texel centres with fixed sizes.
- **Problem:** A pack with `recip` of 256 entries, or `a_reach` of 96², passes the loader and the signature check. The shader then samples with the half-texel offset of a 512 or 64 table. The stacked sub-tables of `a_reach` bleed into each other at the layer borders, and curves shift by up to half a texel. Nothing reports it. The image is silently wrong.
- **Fix:** Smallest fix: pin the shapes in `check_array_shape` to the sizes the shader uses (`{3,64,64}`, `{3,512}`) and reject other packs with a clear error. Only pass sizes as uniforms if other sizes are really wanted.
- **Verify:** New unit test in `test_pack.cpp`: a pack with `recip` of another length must be rejected.
- **Depends on / conflicts with:** `lab/nlglab/pack.py` must export exactly these sizes (it does today, as far as the loader comment says; not read).
- **If we skip it:** The first pack built with a different table size gives wrong colours with no error.

#### FILM-06 A NaN or Inf pixel spreads over the whole halo radius

- **Where:** `engine/src/film/film_pass.cpp` (`xyz_to_half_rgba`, L923 handles NaN only at the very end); `modules/halation/prepass/halation_src.frag`; `gauss_blur.glsl`. No `isnan`/`isinf` exists in any shader (grep).
- **Kind:** bug
- **Priority:** should
- **Confidence:** likely (I did not check whether `develop_scene` can emit NaN or Inf)
- **What this is:** The scene goes to the GPU as fp16. The halation source and the blurs read it.
- **Problem:** The upload passes NaN and Inf through. Values above 65504 become Inf in fp16. One such pixel in the scene (a hot pixel after a division, a clipped highlight with a large gain) enters the halation source. Each blur pass multiplies it by weights and sums it: every pixel inside the blur radius becomes NaN. The final conversion turns NaN into 0. The photo shows a black square of twice the halo radius around one bad pixel. The `max(…, 0.0)` calls in the shader do not help: `max(NaN, 0)` is undefined in GLSL.
- **Fix:** Sanitise once on the CPU at upload: in `xyz_to_half_rgba` replace NaN by 0 and clamp to `[0, 65504]`. It is one compare per channel in a loop that already touches every value.
- **Verify:** New case in `test_film_pass.cpp`: scene with one NaN and one 1e6 pixel, halation on; no output pixel outside the bad one may differ by more than the halo of a 65504 pixel, and none may be 0 where neighbours are bright.
- **Depends on / conflicts with:** The RAW/develop auditor may report the source of such values. This fix is the guard on the film side.
- **If we skip it:** A single bad sensor value can put a black block into a photo with halation, adjacency or Sabattier.

#### FILM-07 `draw()` does not reset the tile origin after a failed strip

- **Where:** `engine/src/film/film_pass.cpp` L1017–1022 (`draw`) against L1131–1135 (`render_region_rgba8`).
- **Kind:** bug
- **Priority:** nice
- **Confidence:** verified
- **What this is:** Both functions use a small guard object that resets the pass state on every exit.
- **Problem:** The guard in `render_region_rgba8` resets `pixel_uv` and the tile origin. The guard in `draw()` resets only `pixel_uv`. When a strip fails (device lost, out of memory) the pass keeps the origin of the last strip. If the same pass object is used again without a new `set_tile_origin`, grain, dither and every `px`-based effect are shifted by that origin.
- **Fix:** Add `p.set_tile_origin(0.0f, 0.0f);` to the guard in `draw()`. One line.
- **Verify:** Read the two guards side by side. No test needed for one line; an error-path test would need fault injection.
- **Depends on / conflicts with:** None.
- **If we skip it:** After a failed development the next use of the same pass can be shifted. Rare.

#### FILM-08 `load_from_memory` checks the byte count but not the shape

- **Where:** `engine/src/film/tables.cpp` L195–213; `engine/src/film/film_pass.cpp` L222–256 (`FilmPass::create`).
- **Kind:** bug
- **Priority:** nice
- **Confidence:** verified (code path), likely (reach: grep finds no caller in `src` or `include` outside `film/tables`; tests and dev tools only)
- **What this is:** A second loader for tables that the lab exports as a manifest plus raw fp16 files. It is not the signed pack path.
- **Problem:** The loader accepts any `shape` whose product matches the file size. `FilmPass::create` then indexes `shape[3]`, `shape[2]`, `shape[0] * shape[1]` and assumes 4 channels. A manifest with `"shape": [107811, 4]` for `a_lut` passes the loader and reads `shape[2]` and `shape[3]` out of bounds. A negative entry wraps in `Table::count()`.
- **Fix:** Check rank and fixed sizes in the loader for the four required tables (`a_lut {3,33,33,33,4}`, `b_lut {33,33,33,4}`, `d_curves {3,1024}`, `a_reach {3,64,64}`), and reject entries ≤ 0. Or delete `load_from_memory`/`load_from_directory` from the release build if only tests use them (grep the tests and the JNI layer first).
- **Verify:** Unit test in `test_preview_tables.cpp` with a wrong-rank manifest: the loader must return an error.
- **Depends on / conflicts with:** Same size list as FILM-05.
- **If we skip it:** No risk for users as long as only tests feed this loader. A crash in a dev tool with a bad export.

#### FILM-09 A pack with a missing array fails with an unreadable error

- **Where:** `engine/src/film/pack.cpp`, `Pack::bake` (uses of `f.arrays.at(...)` / `farr(...)`, e.g. around L682, L801, L805).
- **Kind:** bug
- **Priority:** nice
- **Confidence:** likely
- **What this is:** The bake reads arrays from the film part by name.
- **Problem:** `check_array_shape` checks the arrays that are present. I found no check that every array the bake needs is present (for example `recip` when the film has a reciprocity block). `map::at` then throws `std::out_of_range`. The API layer catches it (`guarded()` in `core/api_util.h`, used by the viewfinder and developer API), so there is no crash. The user-visible error is the text of the standard library ("map::at"), not the name of the missing array. Indexing an empty JSON array is safe (`util/json.cpp` L180–182 returns null).
- **Fix:** At the top of `Pack::bake` (or in `load_part`), check the list of required arrays per film type and return `error = "film part: array X is missing"`.
- **Verify:** Unit test in `test_pack.cpp`: a pack without `recip` but with a reciprocity block gives an error that names `recip`.
- **Depends on / conflicts with:** None.
- **If we skip it:** A broken self-built pack gives an error message nobody can act on. Signed release packs are not affected.

#### FILM-10 Every bake reads, hashes and converts the pack parts again

- **Where:** `engine/src/film/pack.cpp` L489–513 (`load_part`), L650–652 (calls in `Pack::bake`), L899–904 (`std::function` per point); `engine/src/film/film_pass.cpp` L167 and L219 (table copies); `engine/src/core/viewfinder_api.cpp` L58–96 (cache).
- **Kind:** speed
- **Priority:** should
- **Confidence:** verified (work done), needs measurement (milliseconds)
- **What this is:** A bake turns the spectral film data into the GPU tables for one light and one set of baked controls. It runs on a film change and on every change of a baked control that misses the `BakeCache` (6 entries).
- **Problem:** Each bake reads the film and output files from storage, checks SHA-256 over them and converts float to double. Then it computes A (3 × 33³ = 107,811 points × 81 wavelengths with a square root) and B (35,937 points × 81 `pow` calls, twice for print films), with a `std::function` call per point. The finished `PreviewTables` is then copied whole into `tables_`, again into `pending_`, and again into the staging buffer. While the user drags a baked slider (for example the halo radius, `art: baked`), every step that leaves the cache repeats all of this. The file read and the hash are pure repeats.
- **Fix:** (1) Keep the verified, converted parts of the current pack in memory, keyed by path and file hash from the signed list; drop them on pack change. (2) Move the tables instead of copying (`tables_ = std::move(t)`; the caller's copy lives in the cache as `shared_ptr` already or can). (3) Replace the `std::function` in the inner loop by a template parameter. Measure first: if (1) saves less than about 10 % of the bake, do only (2) and (3).
- **Verify:** `test_bake_cache.cpp` and `test_pack.cpp` stay green; bake output must be bit-equal. Log bake time for one film on the Pixel before and after.
- **Depends on / conflicts with:** None. No model change.
- **If we skip it:** Changing a baked control in the viewfinder stays slower than needed; the image lags behind the slider.

#### FILM-11 The bake cache can serve tables of a replaced pack

- **Where:** `engine/src/film/bake_cache.h` L105–107 (`clear`), `engine/src/core/viewfinder_api.cpp` (clears only when `pack_dir` changes), `pack_key.h`.
- **Kind:** bug
- **Priority:** nice
- **Confidence:** likely (I did not check whether the app ever replaces a pack in place while the engine lives)
- **What this is:** The cache key is built from the film id and the bake inputs. The cache is cleared when the pack directory changes.
- **Problem:** If a pack is updated in the same directory (pack download or update while the app runs), the key is the same. The viewfinder shows the tables of the old pack until the entry falls out. The photo is baked without the cache (`develop.cpp` L486), so viewfinder and photo differ.
- **Fix:** Put the hash of the pack's signed file list into the key (it is already read for the signature check). One more field in `pack_key.h`.
- **Verify:** Unit test in `test_bake_cache.cpp`: same film id, different list hash → miss.
- **Depends on / conflicts with:** Easier after FILM-10 step 1, which keeps the hash in memory.
- **If we skip it:** Only matters if packs are replaced in place. Then the viewfinder shows the old film until restart.

#### FILM-12 Per-pixel terms that depend only on uniforms

- **Where:** `engine/shaders/film_common.glsl` L158–160 (`u = 0.5 − sin(asin(1 − 2x)/3)` from `reach`), L324–325 (scan `keep_hue` constants), `neutral_color` L347; generated grain hook (`grain_clump_var`, `w1`, `shrink`, `lam`, `q`: module auditor).
- **Kind:** speed
- **Priority:** nice
- **Confidence:** verified (the terms exist), needs measurement (gain)
- **What this is:** Some values are computed in the fragment shader for every pixel although their inputs are uniforms or come from one table fetch.
- **Problem:** `asin` + `sin` per pixel for the reach mapping could be stored in the `a_reach` table itself at bake time (the table is baked per light anyway). The `keep_hue` constants `x` and `gam` are uniform-only. Each is small. Together they are a few transcendental calls per pixel at 30 fps.
- **Fix:** Bake the reach mapping into `a_reach` (lab and engine together; the table then stores `u`). Move uniform-only constants into spare UBO components, computed in `FilmPass::update`. Do this only if a frame-time measurement shows a gain above the noise; otherwise leave it.
- **Verify:** Parity tests. Frame time on a Mali device.
- **Depends on / conflicts with:** Baking `u` changes the table content: lab mirror and pack rebuild. Module auditor for the grain terms.
- **If we skip it:** A small constant cost per pixel stays.

#### FILM-13 No relaxed precision anywhere in the film shaders

- **Where:** `engine/shaders/film.frag`, `film_common.glsl` (no `precision` or `mediump`, grep); docs/08 §6 no. 6.
- **Kind:** speed
- **Priority:** nice
- **Confidence:** needs measurement
- **What this is:** On Mali and Adreno, `mediump` (SPIR-V RelaxedPrecision) lets the driver use fp16 arithmetic, which is faster and saves power.
- **Problem:** docs/08 recommends fp16 in the shader. The code uses full precision everywhere. Not all of the film math tolerates fp16 (log exposure sums, the hash of grain and dither do not). The output stage after the density (dye mix result, sRGB encode, blend with strength) works on values in `[0, 1]` and would.
- **Fix:** Mark only the final colour stage as `mediump` in one trial. Measure on the Pixel and on one Mali device. Keep it only if the frame time drops and the parity thresholds hold. MoltenVK ignores it, so the emulator cannot show the gain.
- **Verify:** Parity tests on a real device (the emulator does not use reduced precision). Frame time before and after.
- **Depends on / conflicts with:** None.
- **If we skip it:** Nothing breaks. A possible power saving in the viewfinder is not used.

#### FILM-14 Each film change compiles the shader module again

- **Where:** `engine/src/film/film_pass.cpp` L362 (shader module in `FilmPass::create`), `vkGetPhysicalDeviceProperties` call in the same function.
- **Kind:** speed
- **Priority:** nice
- **Confidence:** verified (code), needs measurement (milliseconds)
- **What this is:** `FilmPass::create` runs when the film changes. It creates the fragment shader module from the same SPIR-V every time and builds the pipeline.
- **Problem:** The SPIR-V is the same for all films. Module creation and pipeline build are repeated on each film change, next to the table upload (one blocking job). Whether a pipeline cache is used is in the area of the Vulkan auditor.
- **Fix:** Keep the shader module (and, if the render pass is the same, the pipeline) in the context and share it between `FilmPass` objects. Do it only if a trace shows more than a few milliseconds here.
- **Verify:** Time `FilmPass::create` on the Pixel for a film change.
- **Depends on / conflicts with:** Vulkan/context auditor (pipeline cache).
- **If we skip it:** A film change stays a little slower than needed. Not visible in steady state.

#### FILM-15 Two copies of the XYZ → sRGB matrix with different digits

- **Where:** `engine/shaders/film_common.glsl` L194 (`XYZ_TO_SRGB_L`) and L352 (local `XYZ_TO_SRGB`); `engine/src/util/mat3.h` (`kSrgbFromXyz`, 7 digits).
- **Kind:** lean
- **Priority:** nice
- **Confidence:** verified
- **What this is:** The same colour matrix is written twice in the shader with 4 digits and once in C++ with 7 digits.
- **Problem:** Two shader copies can drift apart when one is edited. The 4-digit and 7-digit versions differ in the fifth digit; a CPU reference and the shader then disagree by about 1·10⁻⁴, which is harmless today but eats part of the test tolerance.
- **Fix:** Keep one shader constant and use it in both places. Use the same digits as `mat3.h` if the lab uses those too (check the lab first; parity decides).
- **Verify:** Parity tests and golden tests stay green.
- **Depends on / conflicts with:** Lab matrix digits.
- **If we skip it:** No visible effect. Small risk of drift.

#### FILM-16 No test for the failure cases above

- **Where:** `engine/tests/test_pack.cpp`, `test_preview_tables.cpp`, `test_film_pass.cpp`.
- **Kind:** missing test
- **Priority:** should
- **Confidence:** likely (grep of the test names; files not read in full)
- **What this is:** The film tests cover parity, tiles equal whole, reciprocity and strength.
- **Problem:** I found no test for: a pack with a table size the shader does not expect (FILM-05), a NaN or Inf scene pixel with a blur prepass (FILM-06), a pack with a missing array (FILM-09). These are the cases where the result is silently wrong or the error is unreadable.
- **Fix:** Add the three tests named under Verify in FILM-05, FILM-06 and FILM-09. Each is a few lines on top of existing fixtures.
- **Verify:** The tests fail before the fixes and pass after.
- **Depends on / conflicts with:** FILM-05, FILM-06, FILM-09.
- **If we skip it:** The fixes can regress unnoticed.

### Known decisions I did not report

- Procedural cell grain instead of a grain texture or bank (docs/11 §3.4, docs/39 P4/P10): patent decision, not touched.
- Strength < 100 % recomputes a grey reference per pixel (docs/27 §9 names the extra texture accesses): documented cost.
- Scene input as fp16 instead of fp32 (comment "12 M3", relative resolution 1·10⁻³): measured decision.
- Strips in Y only, margin Σ ceil(4σ) + 2, one job per strip with wait and yield to the viewfinder: documented in docs/12 and docs/38.
- Halation in the viewfinder at twice the downscale and every second frame: documented.
- Bake cache capacity 6 and the 10-mired bucket for the light (docs/12 §9): documented; photos bake exactly without the cache.
- Gaussian radius ⌊4σ + 0.5⌋ with repeated edge, equal to scipy: needed for parity with the lab.
- One shared linear clamp sampler for all tables and the `tc()` half-texel helper: checked, correct for the sizes in use.
- Stacked sub-tables in `a_lut` and `a_reach`: checked, no bleed between layers with the present sizes.
- UBO `Film` as vec4 only with generated static asserts: checked C++ against GLSL, order matches.
- Dither and grain use global pixel coordinates (`set_tile_origin`): checked, deterministic across strips and regions.
- Descriptor and placeholder handling on release, and the wait for the previous frame before `update`: checked, no leak found on preset change.
- Signed pack path (`read_signed`: Ed25519 over the hash list, SHA-256 per file, no paths outside the root): checked, no finding.
- The features removed for patent reasons (see AGENTS.md): not proposed anywhere.

## Area MOD: Effect modules and generator

### Read

- `docs/46-modules.md` §1, §2, §4, §5 fully; `docs/47-new-optical-effects.md` fully; `docs/48-effects-wave-2.md` §5–§8; `docs/27-preset-strength.md` (grey reference lines only).
- `engine/shaders/gen/module_hooks.glsl` (all 1517 lines), `gen/module_decls.glsl`, `gen/module_uniforms.glsl`, `film_common.glsl`, `film.frag`, `adj_blur.frag`, `gauss_blur.glsl`.
- `engine/src/film/module.h`, `prepass.h`, `tile_blur_prepass.h/.cpp`, `gen/module_ids.h` (ids and ranges).
- All `stage.glsl` (through `module_hooks.glsl`) and all `modules/*/prepass/*.frag`; `halation.h/.cpp`, `scene_optics.cpp`, `multi_exposure.cpp`, the tile blur configs of adjacency, sabattier_film, sabattier_paper.
- `engine.cpp` of all 41 modules with a shader stage, plus diffusion, glow, veil.
- `lab.py` of all modules with a shader stage (compared with the GLSL), plus `grain/cells.py`, diffusion, glow, veil, toning.
- `lab/tools/gen_modules.py`: `_ubo_modules`, `_hook_heads`, `_module_call`, `write_module_decls_glsl`, `write_module_hooks_glsl`.

### Not read

- `lab.py` of the 11 lab-only modules (cross_process, defocus, film_aging, filter, irradiation, pinhole, sandwich, silver_retention, silver_retention_print, stack, starburst). They have no shader stage and no engine cost.
- `modules/lateral_ca/ca.py` and `lateral_ca/lab.py` (the GLSL and `pack_lateral_ca` were read; lab parity of lateral_ca is not checked).
- `modules/toning/engine.cpp`, `scene_optics.h`, `multi_exposure.h`, `engine/src/film/gen/module_uniforms.h`.
- `module_registry.cpp`: only `apply_module_without_hq` and `apply_module_viewfinder`.
- `gen_modules.py`: everything except the shader emit code (settings, Kotlin, strings, parity tables).
- `docs/46` §3, §6–§9 only in parts; `docs/11-film-grain.md` not read (see MOD-08).
- Module READMEs: only adjacency, crossover, sabattier_paper in parts. Module tests: only the test names of scene_optics, multi_exposure, dust; for all others only that a test file and a `parity:` entry exist.
- No build, no device, no measurement. All speed numbers are counts from the code, not timings.

### Findings

#### MOD-01 Bloom downscale takes one sample per small pixel
- **Where:** `modules/scene_optics/prepass/scene_optics_scale.frag:L26-L27`, `modules/scene_optics/prepass/scene_optics.cpp:L249-L253`, `modules/scene_optics/lab.py:L57-L65`
- **Kind:** quality
- **Priority:** should
- **Confidence:** verified (code and arithmetic); how visible it is needs measurement
- **What this is:** Bloom and the film light sources blur a shrunken copy of the scene. The copy is made by `scene_optics_scale.frag`.
- **Problem:** The shrink step reads one bilinear sample per small pixel. The shrink factor is σ/3 for bloom and σ/6 for light sources. Bloom levels are 40·3^i µm. In the viewfinder (about 15–19 µm per pixel) the factors are about 1, 2, 8, 24 and 72. One bilinear sample covers 2×2 source pixels. At factor 24 it sees 4 of 576 pixels. Case: a street lamp 3 pixels wide. It falls between the samples in one frame and on a sample in the next. The wide bloom levels switch on and off when the camera moves. In the photo the wide bloom has the wrong energy for small lamps. The lab does the same (`_resize` uses `map_coordinates(order=1)`), so parity tests pass.
- **Fix:** Average the source over the whole footprint before the blur. Simple way: build the levels as a chain, each level from the level before with a factor of at most 2 (one bilinear sample is then an exact 2×2 box). Change `lab.py::_resize` to the same box average in the same commit. Bloom constants come from a blind comparison; check the look again after the change.
- **Verify:** Lab test: a 2×2 px lamp at 16 different sub-positions; the sum of the scattered light must stay within a few percent. Then the scene_optics parity case and `gen_modules.py --check`.
- **Depends on / conflicts with:** MOD-02 and MOD-10 (same passes; do them together).
- **If we skip it:** Bloom around small lights flickers in the viewfinder and its strength in the photo depends on where the lamp sits on the pixel grid.

#### MOD-02 Light-source prepass keeps two or three full-size fp16 images
- **Where:** `modules/scene_optics/prepass/scene_optics.cpp` (images s0, s1, tmp; scope Global)
- **Kind:** memory
- **Priority:** should
- **Confidence:** verified (arithmetic); real peak needs measurement
- **What this is:** The prepass renders the scene to `s0`, adds the scattered light into `s1`, and the film shader reads the result.
- **Problem:** The images are RGBA16F at full output size. 8160 × 6120 × 8 bytes = 381 MB each at 50 MP (95 MB at 12 MP). With bloom or film light sources on, at least two exist at once: more than 760 MB of GPU memory next to the photo itself. `s0` is only a copy of `scene_xyz`. The alpha channel is unused.
- **Fix:** Do not store `s0`: let the shrink passes read the scene directly (the scene shader path already exists as `chain_scene`). Store only the scattered light, at the size of the finest level that is really blurred, and add it in the film shader. If a full-size target must stay, use a three-channel format where the device supports it. `sabattier_paper` uses RGBA16F for one channel; R16F is enough there.
- **Verify:** Log the allocated bytes of the prepass for a 50 MP photo before and after. Golden images of the scene_optics cases must not change beyond the parity threshold.
- **Depends on / conflicts with:** MOD-01, MOD-10. The texture budget of 19 slots is full; the fix must not need a new slot.
- **If we skip it:** A 50 MP photo with bloom can fail or be killed for memory on mid-range phones.

#### MOD-03 Prepass sources run the whole film chain again
- **Where:** `modules/adjacency/prepass/adjacency_src.frag:L15`, `modules/sabattier_film/prepass/sabattier_film_src.frag:L15-L16`, `modules/sabattier_paper/prepass/sabattier_paper_src.frag:L17-L20`, `modules/halation/prepass/halation_src.frag:L26-L31`
- **Kind:** speed
- **Priority:** should
- **Confidence:** needs measurement
- **What this is:** Each blur prepass first computes its input (density or exposure) with the same chain functions as the film shader.
- **Problem:** The main pass then computes the same values again. With halation and adjacency on (the default of the 57 film presets: halation 120 µm, adjacency 55 µm) `chain_scene` runs three times per output pixel in the photo. With both Sabattier modules it runs five times. `chain_scene` holds all `scene.light` modules. Case: coma on (33 fetches) → about 100 scene fetches per pixel instead of 33. `sabattier_paper_src` even runs the full `chain_film` including grain.
- **Fix:** Measure first. Then let the adjacency source pass write the unblurred density next to the blurred one (same strip image, second attachment) and let the film shader read it instead of computing it again. Check that fp16 is exact enough for density (step about 0.001 at D = 2); if not, keep the recompute. No new texture slot is free, so the unblurred value must share a texture with the blurred one.
- **Verify:** Photo development time for a 50 MP frame with a default film, before and after; parity tests of adjacency, halation, sabattier must stay green.
- **Depends on / conflicts with:** MOD-04 (fewer scene taps make this cheaper too). Halation is Global on purpose (bit-identical strips); do not change that.
- **If we skip it:** Photo development with expensive lens modules takes about three times longer than needed.

#### MOD-04 New lens modules always run in the viewfinder, each tap decodes sRGB
- **Where:** `engine/src/film/gen/module_registry.cpp:L470-L476`, stage files of coma, lens_ghosts, anamorphic, motion_blur, zoom_burst, prism (in `engine/shaders/gen/module_hooks.glsl`)
- **Kind:** speed
- **Priority:** should
- **Confidence:** needs measurement
- **What this is:** Without the high-quality viewfinder the engine switches expensive modules off. The list is bloom, fringe, lateral_ca, halation, adjacency.
- **Problem:** The modules of docs/47 and docs/48 are not in the list. Viewfinder fetch counts per pixel: coma 13, lens_ghosts 15, anamorphic 12, motion_blur 9–10, zoom_burst 9, prism 5. In the viewfinder every `scene_xyz` tap also decodes sRGB and applies the camera correction (3 pow, 1 log2, 3 exp2). Case: preset with coma + lens_ghosts + anamorphic = 40 taps and about 280 pow/exp per pixel at 30 fps.
- **Fix:** Measure frame time on the Pixel and a mid-range phone with each of the six modules on. For modules over budget, add them to `without_hq` in their `module.yaml` or lower the viewfinder tap count. Separate step: convert the camera image to linear scene light once per frame in a small pass, so taps are plain fetches (this belongs to the viewfinder auditor; here only the cost is noted).
- **Verify:** Frame time per module in the viewfinder; `gen_modules.py --check`.
- **Depends on / conflicts with:** The viewfinder input format (other audit area).
- **If we skip it:** Presets with several new lens effects can drop the viewfinder below 30 fps and cost battery.

#### MOD-05 Grey reference of the preset strength runs position-dependent print modules
- **Where:** `engine/shaders/film_common.glsl:L344-L358` (`neutral_color`), `L281-L338` (`film_out` calls `hook_print_ev`, `hook_print_paper`, `hook_print_color` with `px`)
- **Kind:** bug
- **Priority:** should
- **Confidence:** likely (read from code, not rendered)
- **What this is:** With strength ≠ 100 % the shader blends the film image with a neutral image. The neutral image gets its brightness from a grey value that goes through the film (`docs/27` line 112).
- **Problem:** The grey value goes through `film_out` with the real pixel position. So autochrome (mosaic), dodge (map) and sabattier_paper (Mackie texture of the real image) act on the grey. Case: autochrome amount 1, strength 50 %. In the gaps between grains the grey becomes 0, `g` is clamped to 0.005, and the neutral image is almost black there. The neutral reference carries the black mosaic network; `docs/27` says middle grey has the same value at 0, 50 and 100 %. Also all `print.*` modules run twice per pixel when strength ≠ 1 (autochrome: 27 hashes twice).
- **Fix:** Call the grey measurement without the position-dependent print hooks (a flag on `film_out`, like `paper_density_only`), or measure the grey once per frame on the CPU side or in a 1-pixel pass and pass it as a uniform (this was the first design in docs/27 line 60). Mirror the choice in the lab preview.
- **Verify:** Engine test: autochrome on, strength 0: the output must show no mosaic. Existing `strength_zero` tests must stay green.
- **Depends on / conflicts with:** None.
- **If we skip it:** Lowering the strength of autochrome, dodge or paper-Sabattier presets leaves pattern residue and wrong brightness in the neutral part.

#### MOD-06 Multi-exposure position uses nearest-neighbour sampling
- **Where:** `modules/multi_exposure/stage.glsl:L17-L20`
- **Kind:** quality
- **Priority:** should
- **Confidence:** verified (code)
- **What this is:** The earlier exposures are stored in a texture. With "position" on they are moved, rotated and scaled by a 2×2 matrix.
- **Problem:** The texture is read with `texelFetch(ivec2(floor(q)))`. Under rotation or scale this gives stair steps on edges and doubled or dropped pixels. Case: second exposure rotated by 3° → every straight edge shows a step every 19 pixels.
- **Fix:** When position is on, read with `textureLod(multi_exposure_sum, q / size, 0.0)` (bilinear) and keep the outside test. Keep `texelFetch` when position is off, so the result stays bit-identical there. The lab has no position, so this is engine only.
- **Verify:** Engine test: a diagonal edge in the stored exposure, rotation 3°, compare against a CPU bilinear reference.
- **Depends on / conflicts with:** None.
- **If we skip it:** Moved multi exposures look jagged at 100 % view.

#### MOD-07 Dust scratches are thinner than one viewfinder pixel
- **Where:** `modules/dust/stage.glsl:L26-L27`, `L18-L19`; same constants in `modules/dust/lab.py`
- **Kind:** quality
- **Priority:** nice
- **Confidence:** verified (arithmetic)
- **What this is:** A scratch is a line with full cover up to 4 µm and zero from 9 µm from its centre.
- **Problem:** The viewfinder has about 15–19 µm per pixel, a 12 MP photo 8.8 µm. The line is narrower than a pixel. It is sampled at pixel centres only. With the 40 µm sine wave the line turns into dots and gaps in the viewfinder and looks different from the photo. Dust specks at small `size_um` (range starts at 1 µm) vanish the same way.
- **Fix:** Use the pattern that reticulation already has: width `w = max(w0, 0.7 · um_per_px)` and cover scaled by `w0 / w`. Change `lab.py` together. The parity case uses 300 µm specks and 4.x µm pixels, so it stays valid.
- **Verify:** Lab test: mean cover of a scratch at 4.4, 8.8 and 19 µm per pixel must agree within 10 %.
- **Depends on / conflicts with:** None.
- **If we skip it:** Scratches are dotted in the viewfinder and thinner in small photos; a cosmetic difference.

#### MOD-08 Grain computes uniform-only values for every pixel
- **Where:** `engine/shaders/gen/module_hooks.glsl:L732-L740` (`grain_clump_var`), `L758`, `L789-L792`, `L824-L827` (source: `modules/grain/stage.glsl`), `modules/grain/engine.cpp` (`pack_grain`)
- **Kind:** speed
- **Priority:** should
- **Confidence:** verified (code); gain needs measurement
- **What this is:** Grain draws Poisson counts per cell and blurs them with a 5×5 Gaussian cloud. Grain runs only in the photo.
- **Problem:** Several values depend only on uniforms but are computed per pixel: `grain_clump_var` (7 exp, called per layer and again inside the parents), `w1`, `shrink`, and the 25 cloud weights `exp(-0.5·(ox²+oy²)/sig²)` per population. With 3 layers × 2 grain sizes × 2 patterns that is up to 12 × 25 = 300 exp per pixel, 15 billion at 50 MP, before any hash.
- **Fix:** Compute `v_white`, `shrink` and the three distinct cloud weights (distance² 1, 2, 4, 5, 8 → five values) in `pack_grain` and pass them as uniforms; the shader multiplies. Float results can differ in the last bit from the per-pixel exp; the grain parity is statistical, so this is allowed. `docs/11-film-grain.md` was not read; check it for a note that forbids this.
- **Verify:** Grain parity case (statistics) and development time of a 50 MP photo with grain on.
- **Depends on / conflicts with:** MOD-03 (`sabattier_paper_src` runs grain a second time).
- **If we skip it:** Photo development with grain stays slower than needed; no image error.

#### MOD-09 Gaussian blurs compute exp per tap and halation reads its source twice
- **Where:** `engine/shaders/gauss_blur.glsl:L9-L10`, `engine/shaders/adj_blur.frag:L29-L30`, `modules/halation/prepass/halation_blur.frag:L21-L23`
- **Kind:** speed
- **Priority:** nice
- **Confidence:** needs measurement
- **What this is:** Separable Gaussian blur with radius ⌊4σ + 0.5⌋, written to match `scipy.ndimage.gaussian_filter`.
- **Problem:** Each tap computes `exp`. Adjacency at 50 MP with the default 55 µm has σ = 12.5 px → 101 taps per pass, 202 fetches and 202 exp per pixel. Halation pass 1 runs two loops (σ/2 and σ) over the same texels. With different σ per layer `adj_blur` runs three loops over the same texels.
- **Fix:** One loop to the largest radius that accumulates all needed weights per texel. Replace `exp` per tap by the recurrence `w(k+1) = w(k) · r(k)`, `r(k+1) = r(k) · q` (two multiplies). The numbers differ in the last bits from the lab; the parity thresholds are ΔE-based, so check they hold.
- **Verify:** Parity cases of adjacency and halation; time of the prepass for a 50 MP strip.
- **Depends on / conflicts with:** None.
- **If we skip it:** Some wasted GPU time in the photo; no image error.

#### MOD-10 Bloom needs about 22 render passes per frame
- **Where:** `modules/scene_optics/prepass/scene_optics.cpp` (level loop: shrink, blur h, blur v, enlarge-and-add)
- **Kind:** speed
- **Priority:** should
- **Confidence:** needs measurement
- **What this is:** Bloom is a sum of five Gaussians. Each level is shrunk, blurred in two passes, enlarged and added at full size.
- **Problem:** Per frame: source, copy, and 5 × 4 passes = 22 passes. Six of them write a full-size fp16 target (copy and five additive enlargements). Level 0 (σ ≤ 4 px) is blurred at full size. On tile-based mobile GPUs each pass has a fixed cost and a full-size fp16 write costs bandwidth.
- **Fix:** Add all levels in one composite pass that samples the five small images (or add them in the film shader). Build the levels as a pyramid (see MOD-01). Drop the copy (see MOD-02). Five small images do not fit the texture budget of the film shader, so the composite must stay a prepass with its own descriptor set.
- **Verify:** GPU time of the prepass in the HQ viewfinder before and after; scene_optics parity case.
- **Depends on / conflicts with:** MOD-01, MOD-02.
- **If we skip it:** The HQ viewfinder with bloom costs more frame time and battery than needed.

#### MOD-11 Scene modules fetch where the result is known
- **Where:** `modules/prism/stage.glsl:L20-L27`; `modules/zoom_burst/stage.glsl` (tap loop when the protect weight is 0); `modules/fringe/stage.glsl` (16 taps always); `modules/lens_ghosts/stage.glsl` (5 × 8 taps always); `scene_xyz(p)` at the pixel itself in motion_blur, zoom_burst, misregister, fringe, coma, distortion, lateral_ca
- **Kind:** speed
- **Priority:** nice
- **Confidence:** verified (code); gain needs measurement
- **What this is:** Modules that move scene light sample the raw scene several times.
- **Problem:** (1) prism takes 5 fetches where the facet mask `m` is 0; with coverage 0.5 that is half the frame. (2) zoom_burst inside the protect radius samples the same point 8 or 16 times. (3) Seven modules each fetch the raw scene at `p` again for `keep_light`; with three such modules on, the same texel is read three times (and decoded three times in the viewfinder). (4) lens_ghosts samples all five ghosts even where the source point is outside the frame for all taps.
- **Fix:** (1) `if (m <= 0.0) return xyz;` before the loop. (2) `if (k <= 0.0) return xyz;` after the protect weight. Both are safe because the taps use `textureLod`. (3) Fetch the raw scene at `p` once in `chain_scene` and pass it to the hook (hook signature change in the generator template). (4) Skip a ghost when its centre is farther outside than its radius. All four give the same numbers; the lab needs no change.
- **Verify:** Parity cases of prism, zoom_burst (protect case), lens_ghosts stay bit-near; frame time with the module on.
- **Depends on / conflicts with:** MOD-04.
- **If we skip it:** A few wasted fetches per pixel when these modules are on.

#### MOD-12 Three exposure modules each convert log to linear and back
- **Where:** `modules/multi_exposure/stage.glsl:L8-L22`, `modules/light_leak/stage.glsl`, `modules/halation/stage.glsl`; `modules/sabattier_film/stage.glsl` (texture read inside the layer loop)
- **Kind:** speed
- **Priority:** nice
- **Confidence:** verified (code); gain is small
- **What this is:** The hook `exposure.sum` passes log10 H. Each module adds linear light.
- **Problem:** Each of the three modules does `pow(10, v)` and `log(v)/LN10` on a vec3. With all three on: 9 pow and 9 log per pixel where 3 and 3 are enough. sabattier_film reads the same Mackie texel three times in its loop.
- **Fix:** Let the hook `exposure.sum` carry linear H: the chain converts once before and once after (template change in `gen_modules.py`, three small stage edits, lab hooks the same way). Read the Mackie texel once before the loop.
- **Verify:** Parity cases of halation, light_leak, multi_exposure, sabattier_film; `gen_modules.py --check`.
- **Depends on / conflicts with:** None.
- **If we skip it:** Nothing visible; a few percent of shader time in presets with these modules.

#### MOD-13 The same helper functions are copied into several modules
- **Where:** `engine/shaders/gen/module_hooks.glsl`: `grain_hash`, `reticulation_hash`, `uneven_dev_hash`, `scanner_hash`, `projector_hash` (the same lowbias32); `*_rand(ivec2, uint)` three times; value noise twice; `lens_ghosts_dither`, `coma_dither`, `anamorphic_dither` (same R2 dither); frame/orientation block in uneven_dev, instant_chem, scanner, projector; `hue_y1` in `modules/fringe/engine.cpp` and `modules/crossover/engine.cpp`; orientation axis in `pack_haze` and `pack_ground_fog`
- **Kind:** lean
- **Priority:** nice
- **Confidence:** verified
- **What this is:** Each module carries its own copy with its own prefix.
- **Problem:** About 120 lines of GLSL are the same function under five names. A fix to one copy (for example hash quality) will miss the others. `hash12` and `vnoise` already live in the core as shared helpers, so shared helpers are an accepted pattern.
- **Fix:** Move `hash_u32`, `rand_cell`, `r2_dither` and the frame block next to `hash12` in `film_common.glsl`; move `hue_y1` and the orientation axis into a shared engine header. The lab already shares most of these.
- **Verify:** Shaders compile; all parity cases unchanged (the code is identical, so results are bit-identical).
- **Depends on / conflicts with:** None.
- **If we skip it:** More code to read and a risk that copies drift apart.

#### MOD-14 Every film shader carries all modules behind 41 uniform branches
- **Where:** `lab/tools/gen_modules.py:L1527-L1563` (`write_module_hooks_glsl`), `engine/shaders/gen/module_uniforms.glsl`
- **Kind:** speed
- **Priority:** nice
- **Confidence:** needs measurement
- **What this is:** The generator pastes all stage code into one include. Each module is called behind `if (f.mod_<id>[0].x > 0.5)`.
- **Problem:** (1) A module that is off costs one uniform load and one branch: 41 per pixel, small. (2) The compiled shader always contains all code. The five shaders that include it (`film.frag` and four prepass sources) each compile and keep all 41 modules; this costs pipeline build time at start and register pressure on some drivers. (3) The module uniform block has 191 vec4 = 3056 bytes; lateral_ca alone has 102 vec4. (4) Worst case in the photo with every scene module on: about 300 scene fetches per pixel (motion 17, zoom 17, prism 5, misregister 3, fringe 17, ghosts 40, coma 33, anamorphic 24, distortion 2, lateral_ca up to 145), times the prepass repeats of MOD-03.
- **Fix:** Measure pipeline creation time and frame time of an "everything off" preset first. If it matters: let the generator emit one specialization constant per module (`layout(constant_id)`) and AND it into the branch; the engine builds a pipeline per set of active modules and caches it. For lateral_ca, move the 100-vec4 table into a small texture only if a slot becomes free (the budget of 19 is full today).
- **Verify:** Pipeline build time at start and frame time with a plain preset, before and after.
- **Depends on / conflicts with:** Pipeline cache (other audit area).
- **If we skip it:** Probably a small fixed cost per frame and at start; no image error.

#### MOD-15 Two pack functions let NaN switch a module on
- **Where:** `modules/vignette/engine.cpp` (`pack_vignette`), `modules/lateral_ca/engine.cpp` (`pack_lateral_ca`); `pack_grain`, `pack_sabattier_film`, `pack_sabattier_paper` (read of `b.values`)
- **Kind:** bug
- **Priority:** nice
- **Confidence:** likely (the first point is read from code; the missing size check was seen but not traced to a failing caller)
- **What this is:** `pack_<id>` turns settings into uniforms and sets the on flag.
- **Problem:** Most modules test `!(x > 0)`, which is false for NaN. `pack_vignette` and `pack_lateral_ca` test `x != 0.0f` on the raw control. A NaN setting (for example from a broken recipe file) switches the module on and puts NaN into the uniforms; the whole image becomes NaN (black or garbage). The three baked modules read baked value arrays without checking the length.
- **Fix:** Use `std::isfinite(x) && x != 0.0f` in the two functions. Add a length check with a clear error in the three baked readers.
- **Verify:** Unit test: settings with NaN in `vignette.ev` and `lateral_ca.strength` give the "off" uniforms.
- **Depends on / conflicts with:** Settings validation (other audit area) may already reject NaN earlier; then this is only defence in depth.
- **If we skip it:** A broken recipe can produce a black photo instead of ignoring one control.

#### MOD-16 No test for four cases found above
- **Where:** `modules/scene_optics/test_scene_optics.py`, `modules/multi_exposure/test_multi_exposure.py`, `modules/dust/test_dust.py`, `modules/autochrome/test_autochrome.py`
- **Kind:** missing test
- **Priority:** should
- **Confidence:** verified (test names read; test bodies of other modules not read)
- **What this is:** Every module has a `test_<id>.py` and a `parity:` entry. The parity cases run at photo scale (about 4 µm per pixel).
- **Problem:** No test covers: (a) bloom energy of a small lamp at different sub-pixel positions (MOD-01); (b) multi-exposure with position on (the lab has no position, so no parity case can exist) (MOD-06); (c) autochrome, dodge or paper-Sabattier together with strength ≠ 100 % (MOD-05); (d) position-fixed patterns (dust, reticulation, paper_texture, projector) at viewfinder scale 15–19 µm per pixel (MOD-07).
- **Fix:** Add the four tests named in the Verify lines of MOD-01, MOD-05, MOD-06 and MOD-07. Write each test first and see it fail.
- **Verify:** The new tests fail before the fixes and pass after.
- **Depends on / conflicts with:** MOD-01, MOD-05, MOD-06, MOD-07.
- **If we skip it:** These four errors can come back unnoticed.

### Module checklist

Lab comparison result is given where it was done. "lab = GLSL" means constants, order and clamps match.

- adjacency: read yes – MOD-03, MOD-09
- aging: read yes – clean (lab = GLSL)
- anamorphic: read yes – MOD-04, MOD-13 (lab = GLSL)
- autochrome: read yes – MOD-05, MOD-16 (lab = GLSL)
- collodion: read yes – clean (lab = GLSL)
- coma: read yes – MOD-04, MOD-11, MOD-13 (lab = GLSL)
- core: read yes (module.yaml only; no stage) – clean
- cross_process: read no (lab only) – not checked
- crossover: read yes – MOD-13 (lab = GLSL)
- cyanotype: read yes – clean (lab = GLSL)
- defocus: read no (lab only) – not checked
- diffusion: read yes (bake only, runs inside scene_optics) – MOD-01, MOD-10
- distortion: read yes – MOD-11 (lab = GLSL)
- dodge: read yes – MOD-05
- dust: read yes – MOD-07, MOD-16 (lab = GLSL)
- film_aging: read no (lab only) – not checked
- filter: read no (lab only) – not checked
- fringe: read yes – MOD-11, MOD-13 (lab = GLSL)
- glow: read yes (bake only, runs inside scene_optics) – MOD-01
- graduated: read yes – clean
- grain: read yes – MOD-08, MOD-13, MOD-15 (cells.py = GLSL)
- ground_fog: read yes – clean (lab = GLSL; `exp(-1/thickness)` per pixel is trivial)
- halation: read yes – MOD-03, MOD-09, MOD-12
- haze: read yes – MOD-13 (lab = GLSL)
- highlights: read yes – clean (lab = GLSL)
- infrared: read yes – clean (lab = GLSL)
- instant_chem: read yes – MOD-13 (lab = GLSL)
- irradiation: read no (lab only) – not checked
- lateral_ca: read yes (GLSL and engine.cpp; ca.py not read) – MOD-11, MOD-14, MOD-15
- lens_ghosts: read yes – MOD-04, MOD-11, MOD-13 (lab = GLSL)
- light_leak: read yes – MOD-12
- lith: read yes – clean (lab = GLSL)
- matte: read yes – clean (lab = GLSL)
- misregister: read yes – MOD-11 (lab = GLSL)
- motion_blur: read yes – MOD-04, MOD-11 (lab = GLSL)
- multi_exposure: read yes – MOD-06, MOD-12, MOD-16
- paper_texture: read yes – MOD-16 (lab = GLSL; below 20 µm size the relief is per-pixel noise, harmless)
- pinhole: read no (lab only) – not checked
- prism: read yes – MOD-04, MOD-11 (lab = GLSL)
- projector: read yes – MOD-13, MOD-16 (lab = GLSL)
- reticulation: read yes – MOD-13 (lab = GLSL)
- sabattier_film: read yes – MOD-03, MOD-12, MOD-15
- sabattier_paper: read yes – MOD-02, MOD-03, MOD-05, MOD-15
- sandwich: read no (lab only) – not checked
- scanner: read yes – MOD-13 (lab = GLSL)
- scene_optics: read yes – MOD-01, MOD-02, MOD-10, MOD-16 (lab = GLSL, including the one-sample resize)
- silver_retention: read no (lab only) – not checked
- silver_retention_print: read no (lab only) – not checked
- solarization: read yes – clean (lab = GLSL)
- split_tone: read yes – clean (lab = GLSL)
- stack: read no (lab only) – not checked
- starburst: read no (lab only) – not checked
- toning: read partly (lab.py yes, engine.cpp no; bake only) – clean so far
- uneven_dev: read yes – MOD-13 (lab = GLSL)
- veil: read yes (bake only, runs inside scene_optics) – MOD-01
- vignette: read yes – MOD-15 (lab = GLSL)
- zoom_burst: read yes – MOD-04, MOD-11 (lab = GLSL)

### Known decisions I did not report

- `keep_light` and the rule that moving modules sample the raw scene, not the output of earlier modules; distortion misplaces sharp changes of earlier modules (documented).
- 16 / 8 taps for motion_blur and zoom_burst; sparse dithered taps (noise) for lens_ghosts, anamorphic streak and coma tail (docs/47, docs/48).
- Autochrome shows only the average in the viewfinder; reticulation minimum line width 0.7 px.
- Scanner softness and projector keystone left out; scanner samples at output resolution; projector screen attenuation `att`.
- Grain off in the viewfinder; grain mass independent of resolution.
- Halation in the viewfinder: half resolution, 2×2 exposures, every second frame; halation scope Global so that strips are bit-identical; downscale factor at most 4.
- Statistical parity only for dust and paper_texture (sine hash `hash12`).
- Multi-exposure weighting and position exist only in the engine.
- instant_chem pod side; uneven_dev 135 perforation pitch; bloom constants from the blind comparison of 2026-11-15.
- Texture budget of 19 slots and the single shared sampler (MoltenVK limit).
- Checked and correct: ground_fog exponent range, vignette pow domain, collodion edge width, scanner Box–Muller input, solarization fold, highlights monotony, halation_src divide guard, split_tone guards for Y ≤ 0 and Y ≥ 1.

## Area RAW: Raw decode, merge, denoise (CPU)

### Read

Read fully:
- `engine/src/develop/raw.h`, `raw.cpp`, `merge.h`, `merge.cpp`, `denoise.h`, `denoise.cpp`, `opcodes.h`, `opcodes.cpp`,
  `ljpeg.h`, `ljpeg.cpp`, `select.h`
- `engine/src/util/parallel.h`

Read in part (callers and counterparts only):
- `engine/src/develop/develop.cpp` (the five `develop_scene` call sites), `engine/src/core/developer_api.cpp` (merge and
  stack entry points)
- `lab/nlglab/sources/raw.py` (`reconstruct_highlights`, meter), `lab/nlglab/sources/denoise.py` (transform),
  `lab/nlglab/sources/merge.py` (grep for clip handling)
- `devices/camera-google-pixel-11-pro.json` (raw sizes), `docs/12-app-implementation.md` (grep for memory and timing)

### Not read

- `engine/tests/test_raw.cpp`, `test_develop.cpp`, `test_parallel.cpp`, `fuzz_dng_host.cpp`: only the test names and the
  fuzz entry point (the session was interrupted). "No test" statements below rest on the test names and on grep.
- `docs/16`, `docs/10`, `docs/25`, `docs/29`, `docs/32 §11/§14`, `docs/01 §8`: only grep, not read. Because of this I did
  not report the basic merge design (whole-quad shifts, one robust weight per tile, hard validity limit in the bracket
  merge) as findings. A reader of these docs should check RAW-02, RAW-03 and RAW-12 against them.
- `engine/src/util/dither.h`, `mat3.h` (only `inverse_checked`), `json.cpp`, `jpegdec.cpp`: not on my hot path or not read.
- No device numbers. Every speed claim is `needs measurement`.

---

#### RAW-01 Burst merge leaves the bottom rows (and right columns) of the reference device unmerged
- **Where:** `engine/src/develop/merge.cpp:L426-L428` (tile grid), `L545-L579` (assembly, fallback at `L576`),
  `L692-L694` and `L886-L888` (bracket merge, same grid), lab `sources/merge.py` and `sources/hdr.py` (same rule)
- **Kind:** quality
- **Priority:** should
- **Confidence:** verified (code and arithmetic); the visibility in a real photo is `likely`
- **What this is:** The merge covers the image with 32 × 32 tiles in steps of 16. The number of tile rows is
  `(h - 32) / 16 + 1`. Pixels that no tile covers have `wsum = 0` and get the single reference frame.
- **Problem:** The Pixel 11 Pro main camera has an active area of 4080 × 3064
  (`devices/camera-google-pixel-11-pro.json:50`). 3064 is not a multiple of 16: `ty = 190`, the tiles end at row 3056.
  Rows 3056 to 3063 (8 raw rows over the full width) are the unmerged reference. They have the noise of one frame, but
  the written NoiseProfile is divided by `n_eff` (`L587`), so the denoiser treats them as clean. At night this is a
  noisy stripe at one edge of every merged photo (which edge depends on the orientation), as far as DefaultCrop does
  not cut it. Any sensor size that is not a multiple of 16 has the same stripe at the bottom or the right.
- **Fix:** Extend the last tile row and the last tile column to the image border, in lab and engine together. In
  `rows_of_tiles` (and in the bracket loop at `L840-L857`), for `y >= (ty - 1) * step + size` call the tile row
  `ty - 1` with vertical window weight 1 and source row `y + sh.dy` (same for `x` beyond the last tile column). The
  division by `wsum` stays. The fallback at `L576` and `L887` stays for safety.
- **Verify:** New case in `engine/tests/test_raw.cpp` next to `merge_odd_size_and_too_small`: merge 4 noisy frames of a
  flat field of 64 × 72 pixels; the variance of the last 8 rows must fall like the variance of the interior. Then
  `burst_merge_matches_lab` and `bracket_merge_matches_lab` with the changed lab.
- **Depends on / conflicts with:** RAW-08 (same loops)
- **If we skip it:** Night bursts of the reference phone keep a noisy 8-row stripe at one image edge.

#### RAW-02 Highlight reconstruction makes the fully clipped core darker than the ring around it
- **Where:** `engine/src/develop/raw.cpp:L1182-L1204`, lab `lab/nlglab/sources/raw.py:L594-L605`
- **Kind:** quality
- **Priority:** should
- **Confidence:** verified (arithmetic); visibility after the film curve is `likely`
- **What this is:** A pixel with one or two clipped channels gets the clipped channels raised to the brightest
  unclipped channel (white balanced). A pixel with three clipped channels is set to `neutral / max(neutral)`.
- **Problem:** Take `neutral = (0.5, 1.0, 0.65)`. A pixel next to the sun has R = 0.99 (not clipped), G clipped. Its
  white-balanced level is `0.99 / 0.5 = 1.98`, so the result is 1.98 on G. One pixel further R clips too. Now the pixel
  becomes `(0.5, 1.0, 0.65)`, which is white-balanced level 1.0. The brightest part of the light source is one stop
  darker than the ring around it. The step is hard (one pixel).
- **Fix:** In the three-channels case write `neutral[i] / nmin` with `nmin = min(neutral)` instead of
  `neutral[i] / nmax` (engine `L1194`, lab `L604`). Then the core has level `1 / nmin`, which is the upper end of the
  partly clipped range, and the transition is continuous. Change lab and engine together (parity tests).
- **Verify:** New test in `engine/tests/test_raw.cpp`: a radial ramp that clips G first and then R; after
  `develop_scene` the white-balanced luminance must not fall along the ramp. Then `raw_stage_matches_lab`.
- **Depends on / conflicts with:** none
- **If we skip it:** Suns, lamps and specular highlights can show a dark or flat core inside a brighter rim.

#### RAW-03 Burst merge mixes clipped and unclipped values, the result is no longer seen as clipped
- **Where:** `engine/src/develop/merge.cpp:L545-L579`, consumer `engine/src/develop/raw.cpp:L1190`
- **Kind:** quality
- **Priority:** should
- **Confidence:** likely (the code path is verified; the visible fringe is not measured)
- **What this is:** `merge_dngs` averages the reference and the shifted frames with one weight per tile. It has no rule
  for clipped pixels. Highlight reconstruction later looks for values ≥ 0.995.
- **Problem:** Shifts are whole quads (2 raw pixels), so a residual error of ±1 pixel is normal. At the edge of a
  light source the reference has G = 1.0 (clipped, true value unknown) and another frame has G = 0.9. The mean is
  0.95. This is below 0.995, so the pixel is not reconstructed, but its G is too low against R and B (they were never
  clipped). Result: a magenta line around clipped lights in merged photos. One small light in a 32 × 32 tile does not
  lower the tile weight enough to stop this.
- **Fix:** In the output loop (`L574-L579`) keep the reference where it is clipped:
  `if (ref.cfa[p] >= 0.995f) v = ref.cfa[p];`. Same rule in `lab/nlglab/sources/merge.py`. The constant is `kClip`
  of `raw.cpp`; move it to `raw.h` so both files share it.
- **Verify:** New test in `engine/tests/test_raw.cpp`: two frames with a clipped disc, the second shifted by one raw
  pixel pair plus one pixel of blur; every pixel clipped in the reference must be ≥ 0.995 after the merge. Then
  `burst_merge_matches_lab`.
- **Depends on / conflicts with:** RAW-01 (same loop)
- **If we skip it:** Merged night photos can show magenta rims around lamps.

#### RAW-04 BlackLevelDeltaH and BlackLevelDeltaV are ignored
- **Where:** `engine/src/develop/raw.cpp:L475-L507` (CFA), `L431-L463` (LinearRaw); no reference to tags 50715/50716 in
  `engine/src` or `lab/nlglab/sources/raw.py`
- **Kind:** bug
- **Priority:** should
- **Confidence:** verified (the tags are not read); the effect on a real foreign file is `likely`
- **What this is:** The black level is `BlackLevel[y % rr][x % rc]` only.
- **Problem:** The DNG specification adds `BlackLevelDeltaH[x]` and `BlackLevelDeltaV[y]` (relative to the active area)
  to the black level. Converted DNGs of cameras with a row-wise black correction carry these tags. The darkroom can
  import such files. Without the deltas every row or column keeps its black error: horizontal or vertical banding in
  the shadows, which the white balance gains turn into colour bands.
- **Fix:** In `read_dng_memory` read 50715 and 50716 from the raw IFD. Accept them only if the count equals
  `out.width` and `out.height` and all values are finite. In `cfa_value` and in the LinearRaw loop use
  `b = black[...] + delta_h[x] + delta_v[y]`. Keep the check `white > b` for the largest `b`. Same change in
  `lab/nlglab/sources/raw.py` (`read_dng`).
- **Verify:** New test in `engine/tests/test_raw.cpp`: a synthetic DNG with a flat field and a known per-row offset plus
  the matching `BlackLevelDeltaV`; the CFA must be flat after reading. Add the two tags to the seed set of
  `engine/tests/fuzz_dng_host.cpp`.
- **Depends on / conflicts with:** RAW-09 (same loop)
- **If we skip it:** Some imported DNGs show banding and colour casts in the shadows.

#### RAW-05 The inverse of the variance stabilisation is biased dark by S/4
- **Where:** `engine/src/develop/denoise.cpp:L364-L380`, lab `lab/nlglab/sources/denoise.py:L199`
- **Kind:** quality
- **Priority:** should
- **Confidence:** likely (the mathematics is verified; the size on a real night photo needs a measurement)
- **What this is:** Forward: `z = 2/S · sqrt(S·x + 3/8·S² + O)`. Inverse: the exact algebraic inverse.
- **Problem:** The denoiser averages in the `z` domain. The mean of a square root is smaller than the square root of
  the mean, so the algebraic inverse of a smoothed `z` gives a value that is too low by about `S/4` (in units of
  white = 1, for fully smoothed areas). The offset does not depend on the signal. In daylight it is far below one code
  value. At high gain `S` reaches the order of 10⁻³, and the low-light logic works at levels of 2⁻¹¹ ≈ 5·10⁻⁴
  (`raw.h` `LOW_WB_HI`). There the bias is as large as the signal: smooth dark areas are pushed towards 0 (the result is
  clipped at 0 in `L377`), shadows lose detail and the colour of dark areas shifts.
- **Fix:** Use the asymptotically unbiased inverse (Anscombe 1948): replace `0.375 * s * s` by `0.125 * s * s` in the
  inverse only (engine `L373`, lab `L199`). The forward transform stays. This is a formula from the literature, no
  code is taken over. Change lab and engine together.
- **Verify:** New test (engine `test_raw.cpp` or a lab test in `lab/tests`): a flat field with Poisson-Gauss noise at
  `S = 2e-3`, `O = 1e-6`, mean 1e-3; the mean after `denoise` must be within 5 % of the mean before. Today it is lower
  by about `S/4 = 5e-4`. Then `raw_stage_matches_lab` and the night reference photos.
- **Depends on / conflicts with:** none
- **If we skip it:** Night photos keep crushed and colour-shifted shadows that no later stage can repair.

#### RAW-06 WarpRectilinear resamples with bilinear interpolation
- **Where:** `engine/src/develop/opcodes.cpp:L110-L160` (`apply_warp`), lab `lab/nlglab/sources/dng_opcodes.py`
- **Kind:** quality
- **Priority:** should
- **Confidence:** verified (code); the visible loss needs a look at a real photo
- **What this is:** The distortion correction of opcode list 3 samples the full-resolution camera RGB with 2 × 2
  bilinear weights.
- **Problem:** The Pixel DNG carries a warp (comment at `opcodes.cpp:L15`). Bilinear interpolation at a fractional
  offset of 0.5 removes the finest detail completely and keeps 71 % at half the limit frequency; at offset 0 nothing is
  lost. The offset changes slowly over the image, so the photo has rings of sharp and soft detail. Later sharpening
  cannot bring the lost detail back, and it works on uneven input.
- **Fix:** Replace the 2 × 2 bilinear kernel by a 4 × 4 Catmull-Rom kernel (separable cubic, weights from `tx`, `ty`),
  with the source index clamped to the image as now. Keep the single pass for all three colours and the `same`
  shortcut. Clamp nothing else (negative lobes are fine in linear float). Same change in the lab.
- **Verify:** New test in `engine/tests/test_raw.cpp`: warp a fine checker pattern with a pure shift of 0.5 pixel
  (`k0 = 1` plus a tangential term is not needed; use a centre shift); the contrast after the warp must stay above
  80 %. Then `raw_stage_matches_lab`. Measure `RawTimings::opcodes` on the device before and after.
- **Depends on / conflicts with:** RAW-07 (warp buffer)
- **If we skip it:** Photos from cameras with a distortion opcode stay unevenly soft.

#### RAW-07 Bracket merge needs about 2.2 GB at 50 MP and has no size check
- **Where:** `engine/src/develop/merge.cpp:L596-L933`; entry `engine/src/core/developer_api.cpp:L384-L400`
- **Kind:** memory
- **Priority:** should
- **Confidence:** verified (buffer count); the figure is computed, not measured
- **What this is:** `merge_bracket_dngs` holds all frames and all helper planes at once. `merge_dngs` has the guard
  `merge_in_memory`; the bracket merge has none.
- **Problem:** Live buffers during the tile phase for 3 frames, in bytes per raw pixel: frames 3 × 4; `var` and `wts`
  as `double` per quad 3 × 2 × 2; `alpha` 2; `ref_q` 2 (never freed); `acc`, `wsum`, `clip_acc` 3 × 4; `valid` 0.75;
  `vbuf` about 133 MB at 50 MP. Sum ≈ 41 B/pixel: about 510 MB at 12.5 MP and about 2.2 GB at 50 MP. After the tile
  phase `out` (8 B/pixel, `double`) is created while `acc`, `wsum`, `clip_acc` still live. A 50 MP bracket ends in the
  low-memory killer; the header comment of `merge.h:L29-L30` only states the 12 MP figure.
- **Fix:** Four local changes, results unchanged except the last rounding step of the first one:
  1. Drop `wts`: compute `(valid ? 1 : 0) / max(var, 1e-30)` where it is read (`L779`, `L811`, `L831`). Saves 6 B/pixel.
  2. Free `ref_q` after the alignment loop (`L748`) and `var` of non-reference frames is still needed, so keep `var`.
  3. Compute `sc` from `acc / wsum` in the row loop without storing `out`; encode in a second parallel loop directly
     from `acc`, `wsum`, `clip_acc` (drops the 8 B/pixel `out` and the `clipped` plane).
  4. Add a guard like `merge_in_memory` at the start: refuse with a clear error when
     `frames * pixels * 14 bytes` exceeds a budget (for example 1.2 GB), so the app can fall back to the reference frame.
- **Verify:** `bracket_merge_matches_lab` in `engine/tests/test_raw.cpp` (must stay within one 16-bit step). New test for
  the guard like `merge_in_memory_by_bytes`. Peak memory: extend `develop_memory_12mp` in `test_develop.cpp` with a
  3-frame bracket.
- **Depends on / conflicts with:** RAW-01, RAW-08
- **If we skip it:** HDR brackets on 50 MP sensors kill the app; on 12 MP they cost about 100 MB more than needed.

#### RAW-08 Burst merge: redundant `wsum` plane and slow inner loops
- **Where:** `engine/src/develop/merge.cpp:L497-L499` (`value`), `L506-L525` (weights), `L533-L579` (assembly)
- **Kind:** speed
- **Priority:** should
- **Confidence:** needs measurement (the redundancy is verified)
- **What this is:** Pass 1 computes a mean squared difference per tile. Pass 2 adds every frame into `acc` through
  four overlapping tiles per pixel and keeps the sum of the window weights per pixel in `wsum`.
- **Problem:**
  - `wsum` does not depend on the image. It is the product of a row sum and a column sum of the window, and the
    raised-cosine window with half overlap sums to exactly 1 away from the border. The plane costs 4 B/pixel (50 MB at
    12.5 MP, 200 MB at 50 MP), one more write stream in the reference loop and one more read stream in the output loop.
  - Every sample goes through `value()`: two `clamp_same_phase` calls with branches, a `float → double` conversion, and
    `acc[p] = float(acc[p] + double…)`. The loops at `L513-L517` and `L564-L567` run 2 × and 4 × per pixel and frame.
    The clamps stop the compiler from vectorising. For 8 frames at 12.5 MP this is about 600 million clamped samples.
- **Fix:**
  - Replace `wsum` by two vectors `wy[h]`, `wx[w]` (sum of `win` over the tiles that cover the row or column) and use
    `wy[y] * wx[x]` in the output loop. The value can differ in the last float bit; the 16-bit result can differ by one
    step in rare cases, so run the parity test.
  - In both loops test once per tile whether `y + sh.dy`, `x + sh.dx` and the tile size lie inside the image. If yes,
    use row pointers without clamping; else keep the present path. Keep the order of the additions, then the result is
    bit-identical.
- **Verify:** `burst_merge_matches_lab`, `merge_in_memory_by_bytes`, `merge_speed_12mp` (all `engine/tests/test_raw.cpp`).
  Timing with `NLG_MERGE_TIMING=1` on the device ("align frame", "assemble").
- **Depends on / conflicts with:** RAW-01, RAW-03
- **If we skip it:** The merge keeps a plane it does not need and stays slower than necessary on every burst.

#### RAW-09 Reading a DNG: per-pixel double division and modulo, plus a full 16-bit copy
- **Where:** `engine/src/develop/raw.cpp:L305-L306`, `L366-L380`, `L496-L507` (CFA), `L454-L462` (LinearRaw)
- **Kind:** speed
- **Priority:** nice
- **Confidence:** needs measurement
- **What this is:** The file is read into memory, the samples are copied into `img` (uint16), then every sample is
  converted with `(linearize(v) - b) / (white - b)` in `double`, with `y % rr` and `x % rc` per pixel.
- **Problem:** Per pixel: two integer divisions with run-time divisors, a table lookup with `std::min`, one `double`
  division, a conversion to `float`. The loop cannot be vectorised. At 50 MP this is 50 million of each. Memory at this
  point for an uncompressed 50 MP file: file 100 MB + `img` 100 MB + `cfa` 200 MB.
- **Fix:** Build one table of 65536 floats per black-level position (`rr * rc` tables, normally 4, 1 MB) with exactly
  the present `cfa_value` formula, then the pixel loop is `out.cfa[i] = lut[row_sel][x % rc][img[...]]` with the row
  part hoisted out of the `x` loop. The result is bit-identical. Use the table only when `rr * rc <= 16`. For the
  uncompressed little-endian single-strip case, read the samples directly from `data` (unaligned `memcpy` per value or
  per row) and skip the `img` copy (saves 2 B/pixel and one pass).
- **Verify:** `raw_stage_matches_lab`, `compressed_dng_equals_plain`, `read_dng_big_endian`,
  `read_dng_default_white_level_from_bits` (all `test_raw.cpp`); `RawTimings::read` on the device.
- **Depends on / conflicts with:** RAW-04 (deltas make the table depend on the row and column; then keep the table for
  files without deltas only)
- **If we skip it:** Every development and every burst frame pays this pass (twice per frame in the long-burst path).

#### RAW-10 Demosaic: zero fill of the output and a clip map that is always built
- **Where:** `engine/src/develop/raw.cpp:L680`, `L719-L742`
- **Kind:** speed
- **Priority:** nice
- **Confidence:** needs measurement
- **What this is:** `rgb.assign(w*h*3, 0.0f)` zero-fills 12 B/pixel on one thread before every value is overwritten.
  Then a byte map `near` (1 B/pixel) is allocated, zero-filled and scanned for all images.
- **Problem:** At 12.5 MP the zero fill writes 150 MB on one thread (600 MB at 50 MP) and takes the page faults there.
  The clip map costs a second allocation and, when any pixel is clipped, a third full pass with five reads per pixel.
- **Fix:** Allocate `rgb` without the fill (the `Populated` allocator of `denoise.cpp` already does this; move it to a
  shared header and use it here, or keep `std::vector` and accept the fill if the measurement shows no gain). For the
  clip map: let each row block record in the first pass whether it saw a clipped value (one flag per row); in the last
  pass skip rows whose five neighbour rows have no flag. Results are unchanged.
- **Verify:** `demosaic_fast_path_is_bit_exact`, `demosaic_bilinear_near_clip_parity` (`test_raw.cpp`);
  `RawTimings::demosaic` on the device.
- **Depends on / conflicts with:** none
- **If we skip it:** A few tens of milliseconds per photo stay on the table (to be measured).

#### RAW-11 End of `develop_scene`: three full sweeps, one of them on one thread, and a slow meter
- **Where:** `engine/src/develop/raw.cpp:L1272-L1297` (matrix, row shift, scale), `L1109-L1112` (average meter),
  `L1124-L1138` (centre meter)
- **Kind:** speed
- **Priority:** nice
- **Confidence:** needs measurement
- **What this is:** The camera RGB is converted to XYZ in place (parallel), the rows are moved to the front with
  `memmove` on one thread, the meter reads Y, then every value is multiplied by the meter scale (parallel).
- **Problem:** The image (150 MB at 12.5 MP) is read and written three times. The row shift runs on one thread whenever
  the crop origin is not (0, 0) or the crop is narrower than the active area, which is the normal case. The average
  meter sums all pixels on one thread. The centre meter calls `std::log` in `double` for every pixel (12.5 million
  calls; 50 million at 50 MP).
- **Fix:** (1) Meter before the conversion: Y is row 1 of `to_xyz` times the camera RGB, so compute the meter scale
  from that, then do matrix and scale in one parallel pass (`to_xyz * scale`). Y read this way differs from the stored
  float Y in the last bit; check the parity tests. (2) Make the average meter use per-row sums with `parallel_rows`
  like the centre meter. (3) For the row shift, shift in parallel by blocks only when `stride == w` (pure offset);
  else keep the serial loop. The centre meter must stay as it is unless the lab changes too.
- **Verify:** `raw_stage_matches_lab`, `scene_cct_matches_raw_stage`, `meter_view_parity`, `meter_scale_face_region`
  (`test_raw.cpp`), `develop_matches_lab` (`test_develop.cpp`); `RawTimings::xyz_matrix`, `xyz_meter`, `xyz_scale`.
- **Depends on / conflicts with:** none
- **If we skip it:** Each development keeps two avoidable passes over the largest buffer.

#### RAW-12 The darkroom preview runs the whole raw stage at full resolution and shrinks afterwards
- **Where:** `engine/src/develop/raw.cpp:L1223-L1250`; callers `engine/src/develop/develop.cpp:L181`, `L194`
- **Kind:** speed
- **Priority:** should
- **Confidence:** needs measurement (the order of the steps is verified; I did not find a doc that calls it a decision)
- **What this is:** With `max_size > 0`, `develop_scene` demosaics, reconstructs highlights, denoises and applies the
  opcodes on the full active area, and only then takes the box mean down to the preview size.
- **Problem:** Opening a photo in the darkroom costs the full raw time and the full peak memory (24 B/pixel: 300 MB at
  12.5 MP, 1.2 GB at 50 MP) for an image of perhaps 2 MP. `add_exposures` repeats this per extra exposure
  (`develop.cpp:L190-L197`). `open_detail` later develops the file a second time at full size (`develop.cpp:L357-L361`).
- **Fix:** This needs a lab decision, because `darkroom_proxy_matches_lab` compares against
  `raw.develop_scene(max_size=…)`. Smallest step without a model change: keep the full-size result of the first
  `develop_scene` (before the shrink) in the session when memory allows, so `open_detail` does not read and develop the
  file again. Larger step (lab and engine together): for `factor >= 4`, bin the mosaic by same-colour 2 × 2 groups
  before the demosaic and scale the NoiseProfile by 1/4.
- **Verify:** `darkroom_proxy_matches_lab`, `darkroom_crops_like_output` (`test_develop.cpp`); time to first preview in
  the darkroom on the device.
- **Depends on / conflicts with:** none
- **If we skip it:** Opening a photo in the darkroom stays as slow and as memory-hungry as a full development.

#### RAW-13 `low_light`: one pass on a single thread and two extra full planes
- **Where:** `engine/src/develop/raw.cpp:L814-L893`, vertical pass `L851-L864`
- **Kind:** speed
- **Priority:** nice
- **Confidence:** needs measurement
- **What this is:** Low-light handling builds a luminance plane `buf`, a vertical box mean `big` (running sums per
  column, one thread), then a horizontal pass with the fade.
- **Problem:** It runs for every CFA photo, also in daylight, where no pixel is changed. Cost: two planes of 4 B/pixel
  (100 MB at 12.5 MP, 400 MB at 50 MP, on top of the 12 B/pixel image) and a single-threaded pass over the whole image
  with a `double` division per pixel.
- **Fix:** Early out: the fade changes a pixel only if the box mean is below `bright`. The box mean is never below the
  minimum of `buf`. Compute `min(buf)` in the parallel loop at `L841-L848` (per-row minimum, then reduce). If
  `min >= bright` and `level >= LOW_WB_HI`, return before `big` is allocated. For the remaining cases split the
  vertical pass into column blocks with `parallel_rows(w, …)` like `hue_smooth` does at `L967-L987`; the sums per
  column are unchanged, so the result is bit-identical.
- **Verify:** `low_light_parity` (`test_raw.cpp`); `RawTimings::xyz_low_light` on the device for a daylight photo and a
  night photo.
- **Depends on / conflicts with:** none
- **If we skip it:** Daylight photos keep paying for a night feature.

#### RAW-14 `fix_hot_pixels` computes a square root for every pixel
- **Where:** `engine/src/develop/raw.cpp:L641-L654`
- **Kind:** speed
- **Priority:** nice
- **Confidence:** needs measurement
- **What this is:** For each pixel the code takes the maximum of the eight same-colour neighbours, then
  `sigma = sqrt(S·v + O)` in `double`, then tests `v > 2·m + 8·sigma`.
- **Problem:** `sigma >= 0`, so the test can only pass if `v > 2·m`. That is false for almost every pixel, but the
  square root is computed for all of them (12.5 to 50 million per photo).
- **Fix:** Insert `if (!(v > kRatio * m)) continue;` before the `sigma` line. The set of replaced pixels is unchanged.
- **Verify:** `raw_stage_matches_lab` (`test_raw.cpp`); there is no direct engine test of `fix_hot_pixels` by name, so
  add one small case (one hot pixel on a flat field is replaced, a bright 3 × 3 star is not).
- **Depends on / conflicts with:** none
- **If we skip it:** A small avoidable cost in every development.

#### RAW-15 A second thread that calls `parallel_rows` creates its own threads for every section
- **Where:** `engine/src/util/parallel.h:L96-L99`, `L188-L217`; users `engine/src/develop/merge.cpp:L51-L65`
  (`read_parallel`, two readers), `L468-L474` (read-ahead in the long-burst path)
- **Kind:** speed
- **Priority:** nice
- **Confidence:** needs measurement
- **What this is:** The row pool serves one caller at a time. A second caller falls back to creating
  `worker_count() - 1` new threads for that one section and joining them.
- **Problem:** The merge reads frames on helper threads while the main thread aligns. `read_dng` has two or three
  parallel sections per file; `align` has about ten per frame. Whenever both overlap, one side creates up to 7 threads
  for a section of a few milliseconds, and up to 15 threads run on 8 cores. The comment at `parallel.h:L82-L85` says
  the pool exists to avoid exactly this start cost.
- **Fix:** In the fallback branch run the section on the calling thread only (`guarded()` without extra threads) when
  the caller is a helper reader. Simplest form: a thread-local flag set by `read_parallel` and the `load` lambda
  ("this thread must not spawn"), tested at `L201`. The pool caller keeps all cores.
- **Verify:** `engine/tests/test_parallel.cpp` (the three existing cases must stay green; add one for the flag);
  `merge_speed_12mp` and `NLG_MERGE_TIMING=1` on the device.
- **Depends on / conflicts with:** none
- **If we skip it:** The merge keeps short bursts of thread creation and oversubscription.

#### RAW-16 The alignment search range is fixed in raw pixels
- **Where:** `engine/src/develop/merge.cpp:L24`, `L28`, `L206-L241`
- **Kind:** quality
- **Priority:** nice
- **Confidence:** likely (range verified; I have no 50 MP burst to show a failure)
- **What this is:** The global shift is searched on 4 pyramid levels: ±4 on the coarsest (16 raw pixels per step), then
  ±1 per level. The reach is about ±90 raw pixels for every image size.
- **Problem:** On a 50 MP sensor the same hand movement is twice as many pixels as at 12.5 MP. A shift beyond the
  reach gives a wrong global shift, the robust weights fall to near 0, and the burst gives no noise reduction
  (`n_eff ≈ 1`) without any message.
- **Fix:** Choose the number of levels from the size: `levels = 4 + (max(w, h) > 6000 ? 1 : 0)` in lab and engine
  (`kLevels` is used in `pyramid`, `global_shift`, `kMinSide`). Or keep 4 levels and raise `kSearchCoarse` to 8 for
  large images, as `kStackSearchCoarse` already does for the long exposure.
- **Verify:** New test in `test_raw.cpp`: two 50 MP-like frames (a small synthetic size with the level rule scaled)
  shifted by 150 raw pixels must give `mean_weight > 0.5`. Then `burst_merge_matches_lab`.
- **Depends on / conflicts with:** none
- **If we skip it:** High-resolution handheld bursts can silently lose their noise gain.

#### RAW-17 Noise estimate without NoiseProfile copies the image into `double` on one thread
- **Where:** `engine/src/develop/merge.cpp:L400-L407` (`frame_noise`)
- **Kind:** memory
- **Priority:** nice
- **Confidence:** verified
- **What this is:** For a frame without NoiseProfile the function stores `|cfa[x+2] - cfa[x]|` for every pixel in a
  `std::vector<double>` and takes the median.
- **Problem:** 8 B/pixel (100 MB at 12.5 MP, 400 MB at 50 MP) plus a single-threaded `nth_element`, in the bracket merge
  once per frame while all frames are in memory. Camera frames have a profile; an imported or stripped DNG does not.
- **Fix:** Use the sampled median that `denoise.cpp` already has (`sample_step`, `sampled_median`: at least 262144
  samples on a regular grid). Move the two helpers to `denoise.h` and call them here. The lab uses the full median, so
  either sample in the lab too or accept the small difference for files without a profile (state it in the code).
- **Verify:** `burst_merge_matches_lab` and `bracket_merge_matches_lab` use frames with a profile and must not change;
  add one merge case without NoiseProfile to `test_raw.cpp`.
- **Depends on / conflicts with:** RAW-07
- **If we skip it:** Merging foreign frames costs up to 400 MB more for a moment.

#### RAW-18 Tag values are stored as `double`: a large byte tag costs eight times its size
- **Where:** `engine/src/develop/raw.cpp:L60-L63`, `L98-L146`, `L393-L398`
- **Kind:** memory
- **Priority:** nice
- **Confidence:** verified (code); no real file with such a tag at hand
- **What this is:** `read_ifd` stores every value of every tag of IFD 0 and of the SubIFDs as `double`. The budget is
  twice the file size plus 1 MB.
- **Problem:** A foreign DNG with a 16 MB byte tag in IFD 0 (XMP, a maker note, an embedded profile) passes the count
  limit of 2²⁴ and costs 128 MB as `double`, on top of the file and the image. A 60 MB file may take 121 MB of tag
  values. The opcode lists make the same round trip (bytes → double → bytes).
- **Fix:** In `read_ifd` skip tags that the engine never reads when `cnt > 4096`: keep a small allow list for large
  tags (273, 279, 324, 325, 50712, 51008, 51009, 51022). All other users read at most a few dozen values.
- **Verify:** `read_dng_limits_tag_values_and_subifds`, `read_dng_skips_single_broken_tag` (`test_raw.cpp`); add a case
  with a 1 MB tag 700 and check that it is not in `RawImage::tags`.
- **Depends on / conflicts with:** none
- **If we skip it:** Some imported files need far more memory than their size suggests.

#### RAW-19 The fuzz loop stops after `read_dng_memory`
- **Where:** `engine/tests/fuzz_dng_host.cpp:L49`, `L69`
- **Kind:** missing test
- **Priority:** should
- **Confidence:** verified (grep: the file calls only `read_dng_memory`)
- **What this is:** The host fuzz test flips bytes in test DNGs and checks that the reader does not crash.
- **Problem:** A file that the reader accepts goes on to `develop_scene` in the app: hot pixels, demosaic, opcode
  lists 2 and 3 (gain maps, warp), the colour matrices, the meter. The darkroom imports foreign files, so this code
  sees hostile input too. None of it is fuzzed. The same holds for `merge_dngs` with frames that pass the reader.
- **Fix:** In the success branch at `L69` call `develop_scene(raw, Meter::Center, scene, err, 256)` when
  `raw.width * raw.height` is small (the test files are), and check that it returns and that `scene.xyz` has the size
  `width * height * 3`. Add a counter for NaN results and print it (do not fail on NaN at first).
- **Verify:** Run the host fuzz target with the address sanitiser, as it is run today.
- **Depends on / conflicts with:** none
- **If we skip it:** A crash in the stages behind the reader on a foreign DNG is found by a user first.

#### RAW-20 No engine test for highlight reconstruction, merge borders, denoise bias or warp quality
- **Where:** `engine/tests/test_raw.cpp` (test list), `engine/tests/test_develop.cpp`
- **Kind:** missing test
- **Priority:** nice
- **Confidence:** likely (from test names and grep; I did not read the test bodies)
- **What this is:** The raw tests are reader hardening tests and parity tests against lab output.
- **Problem:** Parity tests pass when lab and engine share a defect. RAW-01, RAW-02, RAW-03, RAW-05 and RAW-06 are
  such shared rules. There is no test that states a property of the result (monotone highlights, noise at the border,
  mean kept by the denoiser, contrast kept by the warp).
- **Fix:** Add the property tests named in the Verify lines of RAW-01, RAW-02, RAW-03, RAW-05, RAW-06.
- **Verify:** The new tests fail on today's code and pass after the fixes.
- **Depends on / conflicts with:** RAW-01, RAW-02, RAW-03, RAW-05, RAW-06
- **If we skip it:** Shared defects of lab and engine stay invisible to the test suite.

---

### Peak memory, single 50 MP development (computed, 50 million pixels)

| Point | Live buffers | Bytes |
|---|---|---|
| `read_dng` (uncompressed) | file 100 MB, `img` 100 MB, `cfa` 200 MB | 400 MB |
| demosaic | `cfa` 200 MB, `rgb` 600 MB, `near` 50 MB | 850 MB |
| denoise | `rgb` 600 MB, three planes 600 MB | 1.2 GB |
| warp (list 3) | `rgb` 600 MB, `out` 600 MB | 1.2 GB |
| low light | `rgb` 600 MB, `buf` 200 MB, `big` 200 MB | 1.0 GB |

At 12.5 MP divide by four (peak 300 MB, which matches the 275 MB measured in docs/12). I found no small change that
lowers the denoise peak; `kDenoiseMaxBytes` admits up to 67 MP, which is 1.6 GB.

### Known decisions I did not report

- Malvar-He-Cutler demosaic with bilinear near clipped values (lab rule, parity tested).
- Burst alignment in whole quads, no sub-pixel alignment; one robust weight per tile and frame.
- Hard validity limit `kSat = 0.95` per quad in the bracket merge; `blend_ref` ramp from 0.80.
- Long burst path reads every frame twice to save memory (`merge.h` comment).
- Denoise after the demosaic with three work planes and `MAP_POPULATE` (docs/12, measured).
- Worker threads: at most 8, nice 10, two sit out while the viewfinder runs (docs/38 §13).
- One NoiseProfile for the whole merged image (tiles rejected as ghosts keep single-frame noise).
- Colour matrices: interpolation by inverse temperature between the two calibration illuminants, inverse of
  ColorMatrix; ForwardMatrix is copied but not used.
- Gain map coordinates use `y / h` without the half-pixel centre; the error is far below one code value.
- `kMaxRawSamples`, `kAreaBudget`, `kMaxOpcodes`, the tag budget and the 512 MB file limit (audit 2026-11-26).
- The lossless JPEG decoder: I found no out-of-bounds path (table build, code lengths, restart, truncation checked).
- The TIFF reader: no IFD chain is followed, SubIFDs are limited to 16 and deduplicated, offsets are range checked
  without overflow; I found no remaining hostile-file crash in `read_dng_memory`.

## Area DEV: Development, bokeh, output, build flags

### Read

Read fully:
- `engine/src/develop/develop.cpp`, `develop.h`, `bokeh.cpp`, `bokeh.h`, `bokeh_gpu.cpp`, `bokeh_gpu.h`, `output.cpp`,
  `output.h`, `jpeg.cpp`, `jpeg.h`, `jpegdec.cpp`, `jpegdec.h`, `jxl.cpp`, `jxl.h`, `icc.cpp`, `icc.h`, `tiff_write.h`
- `engine/shaders/bokeh_common.glsl` and all ten `bokeh_*.comp`
- `engine/src/core/developer_api.cpp`, `settings_api.cpp`, `diag.h`
- `engine/CMakeLists.txt`, `core/engine/build.gradle.kts`, `gradle.properties`
- `engine/src/util/dither.h`, `util/parallel.h`
- `engine/src/film/film_pass.cpp` L686-L1194 (`OffscreenRenderer`: setup, upload, strips, readback, region)

Read in part (only what a finding needed):
- `engine/src/film/film_pass.cpp` L525-L640, `film_extras.cpp` L108-L150, `modules/*/prepass/*.cpp` and
  `modules/*/engine.cpp` (grep for the pixel size), `engine/shaders/gen/module_hooks.glsl` (grep for `f.geo.z`)
- `engine/src/util/activity.h` L1-L100, `engine/src/vk/resources.cpp` (grep for `OneShot`, `hung`, `lost`)
- `engine/tests/test_develop.cpp` L585-L691, `test_output.cpp` L157-L236, `test_bokeh.cpp` L31-L100, and the test
  lists of `test_develop.cpp`, `test_output.cpp`, `test_bokeh.cpp`, `test_stack.cpp`
- `core/settings/.../AppSettings.kt` (`Aspect`), `DevelopService.kt` (grep), docs/09 §3, docs/14 §4.4

### Not read

- `engine/src/core/crash.cpp`: not read.
- `engine/tests/test_golden.cpp`, `test_lens.cpp`: not read. `test_stack.cpp`: test names only.
- docs/32 §13-§14, docs/38 round 9, docs/03, docs/42, docs/43, docs/10, docs/21, docs/12 §6: not read in full. I
  only grepped them for the decisions named below. A finding that depends on an unread doc says so.
- Sharpening, dynamics and dehalo (docs/10): no code for them is in the files of this area. Not audited.
- `engine/src/jni/jni.cpp`: only grepped for pixel loops (there are 3 `for` loops, none over pixels).
- `film_pass.cpp` outside the lines above, `raw.cpp`, `merge.cpp`, `denoise.cpp`, `ljpeg.cpp`, `opcodes.cpp`.
- Nothing was built, run or measured. Every time or size number below is computed from the code.

### Step order of a development (for orientation)

`Developer::develop` (`develop.cpp:L447-L596`):
1. Read DNG, raw stage → `scene.xyz` (float, 12 B/px).
2. Bokeh on the scene light (debug build only, `NLG_BOKEH`).
3. Bake tables, create `FilmPass`, set module inputs and depth.
4. `OffscreenRenderer::set_input`: creates input image (fp16 RGBA, 8 B/px), strip target, readback buffer
   (8 B/px, whole image), then a staging buffer (8 B/px) for the upload. Then `scene.xyz` is freed.
5. `render_half`: light sources/halation once (split jobs), then one GPU job per strip, each with a copy into the
   readback buffer and a blocking wait.
6. `encode_output` on the CPU: rotate, crop, optional Lanczos resize, colour space, tone curve, dither, JPEG / JXL /
   TIFF. Or `encode_rgba8` for the plain RGBA path.

Bytes per pixel alive at the same time (from the code, full-size buffers only):

| Moment | Buffers | B/px | 12.5 MP | 50 MP |
|---|---|---|---|---|
| Upload (step 4) | xyz 12 + staging 8 + input 8 + readback 8 | 36 | 450 MB | 1.8 GB |
| Bokeh on GPU (step 2) | xyz 12 + coc 4 + pos 4 + GPU buffers 24 | 44 | 550 MB | 2.2 GB |
| Encode JPEG, no resize | readback 8 + input 8 + rgb8 3 + file ≈1 | 20 | 250 MB | 1.0 GB |
| Encode TIFF16 | readback 8 + input 8 + rgb16 6 + file 6 | 28 | 350 MB | 1.4 GB |

The raw stage before step 4 is not counted here (other auditor).

---

#### DEV-01 Halation, adjacency, bloom and Mackie lines ignore the film format and the crop; grain uses them
- **Where:** `engine/src/film/film_pass.cpp:L740`, `L847-L848`, `L1016`, `L1129` (pixel size of the prepasses);
  `engine/src/film/film_extras.cpp:L115` (`set_geometry`, feeds `f.geo.z` in the shader);
  `engine/src/develop/develop.cpp:L530` (pixel size of the settings); `modules/grain/engine.cpp:L96`
- **Kind:** quality
- **Priority:** should
- **Confidence:** verified (code path traced). Not verified: what the lab does for the same case.
- **What this is:** `develop()` sets `s.um_per_px = format_long_mm · 1000 / long side of the crop`. Only the grain
  module reads this value. Every prepass (halation radius, adjacency sigma, Mackie lines, bloom radii) and the
  shader uniform `f.geo.z` (autochrome mosaic, reticulation, frame geometry) get `36000 / max(w, h)` of the whole
  scene from `OffscreenRenderer::setup`.
- **Problem:** The two pixel sizes agree only for 3:2, 4:3 and 16:9 at zoom 1. Sensor 4080 × 3072:
  - 1:1 (56 mm): grain uses 56000 / 3072 = 18.2 µm/px, halation uses 8.8 µm/px. Halation is 2.07 times too wide for
    a 6×6 negative.
  - 5:4 (120 mm): grain 31.3 µm/px against 8.8 µm/px. Factor 3.5.
  - 65:24 (65 mm): factor 1.8.
  - Zoom 2 at 3:2: grain 17.6 µm/px against 8.8 µm/px. Factor 2.
  So a 4×5 photo has the fine grain of large format but the halation, bloom and edge effects of 35 mm film.
  docs/14 §4.4 and docs/09 §3.4 decide the grain scale only. I found no decision for the other effects.
- **Fix:** In `OffscreenRenderer::setup` and `draw` / `render_region_rgba8`, take the pixel size from
  `pass_.last_settings().um_per_px` when it is > 0, else keep `36000 / max(w, h)`. `develop()` already calls
  `pass.update(s)` before `set_input`, so the value is there in `setup` (needed for `tile_margin`). In
  `DarkroomSession::set_look`, call `pass->update` with the pixel size before `set_input`, or recompute the margin.
  This changes the film model output: check how `lab` scales halation for a format, and change lab and engine
  together (parity tests).
- **Verify:** New case in `engine/tests/test_output.cpp` (next to `develop_to_jpeg_file`): develop a point light
  with `format_long_mm` 36 and 120 at the same crop and check that the halation width in pixels scales by 36/120.
  Then the lab parity tests.
- **Depends on / conflicts with:** DEV-02 (same value in the darkroom).
- **If we skip it:** Medium and large format photos and all zoomed photos keep 35 mm halation and edge effects.

#### DEV-02 Darkroom preview uses a different film scale than the exported photo
- **Where:** `engine/src/develop/develop.cpp:L321` (preview), `L418` (region), against `L530` (photo) and `L263`
  (preview bokeh, which does use the crop)
- **Kind:** quality
- **Priority:** should
- **Confidence:** verified
- **What this is:** `prepare_render` sets `um_per_px = 36000 / max(scene_.width, scene_.height)`. The photo uses
  `format_long_mm · 1000 / max(crop.w, crop.h)`.
- **Problem:** The preview ignores the crop (aspect, zoom) and the film format. For 1:1 (56 mm) the correct preview
  value is 56000 / (0.75 · L) = 74667 / L, the code uses 36000 / L. The grain in the preview is 2.07 times coarser
  than in the export. For zoom 2 at 3:2 it is 2 times coarser. The session also has no way to learn the format: the
  C API `nlg_darkroom_open` has no `format_long_mm`.
- **Fix:** Add `format_long_mm` to `DarkroomSession::open` and `nlg_darkroom_open` (default 36). In
  `prepare_render` use `format_long_mm · 1000 / max(crop_.w, crop_.h)`. In `render_detail_into` use
  `format_long_mm · 1000 / max(full_.width, full_.height)` (`full_` is already cropped). Use the same value in
  `update_bokeh` instead of `OutputOptions{}.format_long_mm`.
- **Verify:** Extend `darkroom_crops_like_output` in `engine/tests/test_develop.cpp`: with zoom 2 and with aspect
  1.0 / 56 mm, the `um_per_px` of the session must equal the one of `develop()` scaled by the preview factor.
- **Depends on / conflicts with:** DEV-01.
- **If we skip it:** The darkroom shows a grain size that the saved photo does not have, for every format except
  3:2, 4:3 and 16:9 at zoom 1.

#### DEV-03 Lanczos resize in linear light can ring to black next to bright edges
- **Where:** `engine/src/develop/output.cpp:L37-L69` (taps), `L166-L194` (resize), `L131-L134` (`y <= 0` → black)
- **Kind:** quality
- **Priority:** should
- **Confidence:** likely. The negative lobes and the clip to black are verified in the code. The size of the
  undershoot (several percent of the edge step for Lanczos 3) is the known property of the kernel, not measured here.
- **What this is:** Every size change (megapixel setting, reference frame, every zoomed photo) runs a Lanczos 3
  filter on linear light. The result is not limited.
- **Problem:** At an edge from 0.02 (night sky) to 1.0 (lamp), an undershoot of a few percent of the step is larger
  than the dark value. The pixel becomes negative, `to_output_space` returns black. Result: a thin black line
  around lamps and blown windows. In linear light the dark side has no headroom, so this is worse than in a gamma
  resize. No test covers a high-contrast edge.
- **Fix:** In both passes of the resize, track the minimum and maximum of the source samples that have a non-zero
  weight for the output sample, and clamp the sum to that range. This is one `min`/`max` per tap. The filter stays
  Lanczos 3 everywhere else.
- **Verify:** New test in `engine/tests/test_output.cpp`: half image 0.02, half image 1.0 (fp16), `encode_output`
  with a 2:1 reduction and a 1:2 enlargement to `Rgba8`. No pixel may be darker than the value of the dark half
  minus the dither.
- **Depends on / conflicts with:** DEV-05 (same loops).
- **If we skip it:** Resized night photos can show dark rims around light sources.

#### DEV-04 Peak memory of the film stage: readback is allocated before the upload, and the GPU input stays alive during encoding
- **Where:** `engine/src/film/film_pass.cpp:L736-L763` (input image and readback buffer in `setup`), `L855-L864`
  (staging buffer of the upload), `engine/src/develop/develop.cpp:L536-L552`, `L584-L593`
- **Kind:** memory
- **Priority:** should
- **Confidence:** verified (buffer lifetimes traced; sizes computed, not measured)
- **What this is:** `set_input` first creates the readback buffer for the whole image, then uploads through a
  staging buffer while `scene.xyz` is still alive. The renderer lives until `develop()` returns.
- **Problem:** At the upload, 36 B/px are alive: 1.8 GB for 50 MP. During `encode_output` the input image (8 B/px,
  400 MB at 50 MP) and all prepass images are still allocated but no longer used. The memory test
  `develop_memory_12mp` only covers the plain RGBA path at 12 MP.
- **Fix:** (1) Create `o.readback` at the start of `draw()` when it does not exist, not in `setup`. This takes
  8 B/px off the upload peak. (2) Add `OffscreenRenderer::release_gpu_inputs()` that destroys the input image, the
  extras and the strip target and keeps only the readback buffer. Call it in `develop()` after `render_half` and
  `learn_stripes`, before the output stage. This takes 8 B/px plus the prepass images off the encode peak.
- **Verify:** Extend `develop_memory_12mp` in `engine/tests/test_develop.cpp` with a JPEG request and print the
  bytes per pixel before and after. The image must stay equal.
- **Depends on / conflicts with:** none.
- **If we skip it:** 50 MP photos need about 400 MB more than necessary at two moments.

#### DEV-05 The resize keeps a full-height intermediate image
- **Where:** `engine/src/develop/output.cpp:L165-L194`
- **Kind:** memory
- **Priority:** should
- **Confidence:** verified
- **What this is:** The horizontal pass writes `mid` with `r.h × ow × 3` floats. Then the vertical pass writes
  `res` with `oh × ow × 3` floats. The comment says no intermediate image of the whole crop is kept; `mid` is one.
- **Problem:** 50 MP (8160 × 6120) to 12.5 MP (4080 × 3060): `mid` = 6120 × 4080 × 12 B = 300 MB, `res` = 150 MB,
  both alive together with the 400 MB readback buffer and (today) the 400 MB input image.
- **Fix:** Run the vertical pass first is not smaller. Instead process in bands of output rows: for a band of
  output rows, compute the horizontal pass only for the source rows `tv.start[j] … tv.start[j] + tv.count[j]` of
  that band into a per-thread buffer, then the vertical sum. `mid` then has band size. Write the result of step 3
  (colour space, tone curve) directly from the band, so `res` is not needed either.
- **Verify:** `aspect_crop_and_size` and `encode_output_all_orientations` in `engine/tests/test_output.cpp` must
  give the same bytes as before. Memory: the extended test from DEV-04 with `megapixels` set.
- **Depends on / conflicts with:** DEV-03 (same loops; do both in one change).
- **If we skip it:** A 50 MP photo with a size setting needs about 450 MB extra during the output stage.

#### DEV-06 GPU bokeh: each pixel is put into the box of two layers, but belongs to one
- **Where:** `engine/src/develop/bokeh_gpu.cpp:L185-L205`; compare `engine/src/develop/bokeh.cpp:L439-L442`
- **Kind:** speed
- **Priority:** should
- **Confidence:** verified for the code; the time saved needs measurement
- **What this is:** The layer plan widens the box of layer `floor(pos)` and of layer `ceil(pos)` for every pixel
  ("all pixels with |pos − l| < 1"). The assignment itself is hard: `alpha_at` gives a pixel only to
  `floor(pos + 0.5)` (shader and CPU path). The CPU path builds its box from the hard assignment only.
- **Problem:** On a depth ramp (ground plane), the box of each layer covers twice the depth range it needs. All
  passes of the layer (down, region, 8 Gauss passes, fill, convolution, composite) run over up to twice the area.
  The extra area holds no content and changes nothing in the result. The "further forward" flag only matters
  within the margin, which the plan adds anyway.
- **Fix:** In the loop at `L197-L203`, use only `l = int(std::floor(p + 0.5f))`.
- **Verify:** `bokeh_matches_lab` and `bokeh_gpu_bands_with_viewfinder_equal_whole` in
  `engine/tests/test_bokeh.cpp` must pass unchanged. Compare `Result::bokeh_ms` before and after on a ramp scene.
- **Depends on / conflicts with:** none.
- **If we skip it:** The photo bokeh does up to twice the GPU work on scenes with a continuous depth ramp.

#### DEV-07 GPU bokeh: the fill passes run in full even when nothing is filled
- **Where:** `engine/src/develop/bokeh_gpu.cpp:L365-L373`; `engine/shaders/bokeh_gauss_v.comp:L9-L18`,
  `bokeh_gauss_h.comp`, `bokeh_region.comp`, `bokeh_region_h.comp`
- **Kind:** speed
- **Priority:** should
- **Confidence:** verified for the code; needs measurement
- **What this is:** For every layer the GPU runs region (2 passes), Gauss (2 passes × 4 planes, up to 65 taps
  each) and fill over the whole grid of the layer. The CPU path computes the Gauss only in the box of the pixels
  to fill and returns early when there are none (`bokeh.cpp:L292`, `L327`).
- **Problem:** `bokeh_gauss_v.comp` sums all taps and only then tests `flags & 2`. For the three colour planes the
  sum is thrown away for every pixel that is not filled, which is nearly all of them. For the front-most layer no
  pixel is "further forward", so all 11 dispatches do nothing. With radius 8 the Gauss costs 8 × 33 taps per grid
  pixel against 361 taps of the convolution: the same order of work.
- **Fix:** (1) In `bokeh_gauss_v.comp`, return before the loop when `(flags[j] & 2u) == 0u` (this also holds for
  plane 3: `den` is only read at filled pixels). (2) On the host, skip `kRegion … kFill` for the layer with the
  highest `l` in `plans` (nothing lies in front of it). The result does not change.
- **Verify:** `bokeh_matches_lab` in `engine/tests/test_bokeh.cpp`; compare `Result::bokeh_ms`.
- **Depends on / conflicts with:** none.
- **If we skip it:** The bokeh of a photo spends a large share of its GPU time on results it discards.

#### DEV-08 GPU bokeh: 44 B/px at the peak, 8 of them avoidable; no size limit on the GPU path
- **Where:** `engine/src/develop/bokeh_gpu.cpp:L187`, `L236-L252`; `engine/src/develop/bokeh.cpp:L797-L818`
- **Kind:** memory
- **Priority:** nice
- **Confidence:** verified (sizes computed)
- **What this is:** `pos` is built in a vector and then copied into the mapped buffer 1. `coc` stays alive in the
  caller for the whole GPU run. All nine buffers are host-visible.
- **Problem:** xyz 12 + coc 4 + pos 4 + buffers 24 = 44 B/px: 550 MB at 12.5 MP, 2.2 GB at 50 MP.
  `kBokehCpuFallbackMaxPx` limits only the CPU fallback.
- **Fix:** Create the buffers after the plan as now, but write `pos` straight into `gpu.buf[1].mapped` in a second
  short loop and drop the vector (the plan loop only needs the row ranges). Pass `coc` by rvalue and free it after
  `pos` is written. Saves 8 B/px.
- **Verify:** `bokeh_matches_lab`; peak memory with `/proc/self/clear_refs` as in `develop_memory_12mp`.
- **Depends on / conflicts with:** DEV-06 (same loop).
- **If we skip it:** Bokeh on a 50 MP photo needs about 400 MB more than necessary.

#### DEV-09 GPU bokeh decides once whether the viewfinder runs
- **Where:** `engine/src/develop/bokeh_gpu.cpp:L257`, `L286-L290`
- **Kind:** speed
- **Priority:** nice
- **Confidence:** verified
- **What this is:** `split` is read once before the first layer. Without it, all dispatches of a layer go into one
  GPU job.
- **Problem:** Gallery or leftover development starts with bokeh, then the camera opens: the rest of the bokeh
  runs as one job per layer and the viewfinder waits for each. `develop.cpp:L539-L541` handles exactly this case
  for the film strips ("the viewfinder may start meanwhile"); the bokeh does not.
- **Fix:** Replace the constant by a call to `activity::viewfinder_active()` at the start of `run` and in `flush`.
  The image does not depend on it (test `bokeh_gpu_bands_with_viewfinder_equal_whole`).
- **Verify:** `bokeh_gpu_bands_with_viewfinder_equal_whole`, with the fake viewfinder started after the first layer.
- **Depends on / conflicts with:** none.
- **If we skip it:** The viewfinder can stutter for the length of a bokeh when it starts during one.

#### DEV-10 Preview and viewfinder clip per channel; the saved file maps the gamut differently
- **Where:** `engine/src/film/film_pass.cpp:L918-L930`, `L971-L989` (preview, plain RGBA);
  `engine/src/develop/output.cpp:L123-L145` (file)
- **Kind:** quality
- **Priority:** nice
- **Confidence:** likely. The two code paths are verified. Not verified: how often the film pass delivers values
  outside 0 … 1 (I did not read the end of the film chain).
- **What this is:** The darkroom preview and the plain path clamp each channel to 0 … 1. The file path moves the
  colour toward grey of the same luminance, and sets every pixel with luminance ≥ 1 to white.
- **Problem:** Linear (2.0, 0.9, 0.3): the preview shows a saturated orange (255, 242, 148); the file shows pure
  white because Y = 1.09. Out-of-range colours look different in the darkroom and in the saved photo.
- **Fix:** Use `to_output_space(…, OutputSpace::Srgb)` in `encode_into` and in the region encode, before the tone
  curve, instead of the per-channel table lookup. Keep the 65536-entry table for pixels that are already in range
  (all three halves ≤ 1.0 and non-negative) so the fast path stays.
- **Verify:** New case in `engine/tests/test_output.cpp`: the same fp16 buffer through `encode_output` with
  `Rgba8` (cropped, so the file path runs) and through `encode_rgba8` must give the same bytes.
- **Depends on / conflicts with:** none.
- **If we skip it:** Very bright saturated colours can differ between darkroom and file.

#### DEV-11 JPEG XL is fed 8-bit data with the JPEG dither baked in
- **Where:** `engine/src/develop/output.cpp:L214-L252`, `engine/src/develop/jxl.cpp:L31-L51`
- **Kind:** quality
- **Priority:** nice
- **Confidence:** verified for the code; the gain in file size and banding needs measurement
- **What this is:** The JXL path quantises to 8 bit with the coarse 2-pixel noise that was designed to survive
  JPEG 95 (`dither.h`), then encodes lossy with `bits_per_sample = 8`.
- **Problem:** JPEG XL stores float XYB and needs no 8-bit input. The encoder spends bits on the dither noise, and
  the file is limited to 8-bit precision although docs/09 §3 lists JPEG XL as "8–16 bit".
- **Fix:** For `OutputFormat::Jxl`, build a `uint16_t` RGB buffer like the TIFF branch (no dither), set
  `info.bits_per_sample = 16` and `JXL_TYPE_UINT16`. Costs 3 B/px more during the encode.
- **Verify:** `develop_to_jpeg_file`-style case for JXL in `engine/tests/test_output.cpp` (file decodes, size is
  not larger than today); visual check of a dark gradient.
- **Depends on / conflicts with:** DEV-12 (same buffer code).
- **If we skip it:** JXL files stay 8 bit and carry noise that only JPEG needs.

#### DEV-12 TIFF 16: two full copies of the pixels and one `pow` per sample
- **Where:** `engine/src/develop/output.cpp:L199-L213`, `L263-L296`
- **Kind:** memory
- **Priority:** nice
- **Confidence:** verified for the code; the time needs measurement
- **What this is:** The TIFF branch fills `rgb` (6 B/px), then `encode_tiff16` copies it into `out` (6 B/px). The
  tone curve is `encode_srgb` with `std::pow` for each of 3 samples per pixel. The 8-bit branch uses a table.
- **Problem:** 50 MP: 300 MB extra copy, and 150 million `pow` calls. Also: the source is fp16 (11-bit mantissa),
  so between 0.5 and 1.0 linear the file has steps of about 17 code values of 65535. The file is 16 bit in
  format, about 12 bit in content. This is a limit of the fp16 render target, not a bug.
- **Fix:** Build the header first (`tiff_head` needs only sizes), resize `out` once, and write the samples straight
  into `out` behind the header. Replace `pow` by a table over the 65536 fp16 values (like `half_to_srgb255`) when
  no resize ran, or by a 16384-entry table with linear interpolation.
- **Verify:** `jpeg_and_tiff_structure` in `engine/tests/test_output.cpp`; byte-equal TIFF before and after for a
  test image (table path: allow ±1 code value).
- **Depends on / conflicts with:** DEV-11.
- **If we skip it:** TIFF export of large photos stays the most memory-hungry output path (28 B/px).

#### DEV-13 TIFF writer wraps silently above 4 GB of pixels
- **Where:** `engine/src/develop/output.cpp:L264`, `L279-L280`
- **Kind:** bug
- **Priority:** nice
- **Confidence:** verified
- **What this is:** `pixels = uint32_t(w · h · 6)` is used for StripByteCounts, for `resize` and for `memcpy`.
- **Problem:** From 715.8 MP on, the value wraps: the file is too short and the tag is wrong, with no error. Not
  reachable with today's sensors (50 MP = 300 MB). `megapixels` can enlarge, so the limit depends on the caller.
- **Fix:** In `encode_output`, return an error for `Tiff16` when `size_t(ow) · oh · 6 + header` exceeds
  `UINT32_MAX`.
- **Verify:** Unit case in `engine/tests/test_output.cpp` that calls `output_size`-level check with a large size
  (no allocation needed if the check runs before the buffers).
- **Depends on / conflicts with:** none.
- **If we skip it:** Nothing happens today; a later very large export would write a broken file.

#### DEV-14 JPEG encoder uses the standard Huffman tables
- **Where:** `engine/src/develop/jpeg.cpp:L25-L51`, `L305-L322`
- **Kind:** lean
- **Priority:** nice
- **Confidence:** likely (optimised tables usually save several percent; not measured on NLG photos)
- **What this is:** The encoder writes the Annex K tables and codes every photo with them.
- **Problem:** Photos with strong grain at quality 95 have a symbol statistic far from the Annex K tables. Files
  are larger than needed at the same quality. Speed and correctness are fine: rows are coded in parallel, edge
  blocks repeat the last pixel, 4:2:0 averages 2 × 2.
- **Fix:** The coefficients of a row are already kept per thread before coding (`coef`). Count symbol frequencies
  in a first parallel pass, build the four tables (length-limited to 16 bits, T.81 Annex K.2), then code. This
  doubles the DCT work unless all coefficients are kept (2 B × 3 per px at 4:4:4), so measure both.
- **Verify:** New test in `engine/tests/test_output.cpp`: encode with `encode_jpeg`, decode with
  `decode_jpeg_baseline`, same pixels as with the standard tables, smaller file.
- **Depends on / conflicts with:** DEV-15 (round-trip test).
- **If we skip it:** JPEG files stay a few percent larger.

#### DEV-15 No on-device test decodes what the JPEG encoder writes
- **Where:** `engine/tests/test_output.cpp:L157-L202`
- **Kind:** missing test
- **Priority:** should
- **Confidence:** verified
- **What this is:** `jpeg_and_tiff_structure` checks the markers and writes two pattern files for a check in the
  lab. Nothing in the engine tests decodes the stream.
- **Problem:** A wrong bit in `append_bits` (row sections are shifted by `k` bits and stitched), a wrong DC
  predecessor at a row start, or a broken edge block at a size that is not a multiple of 8 or 16 passes the
  engine tests. The engine has its own baseline decoder in the same library.
- **Fix:** Add a test: encode 37 × 21, 16 × 16, 1 × 1 and 255 × 257 in 4:4:4 and 4:2:0 with `encode_jpeg`, decode
  with `decode_jpeg_baseline`, check size and PSNR above a threshold (e.g. 35 dB at quality 95 for a smooth
  pattern).
- **Verify:** The new test in `engine/tests/test_output.cpp`.
- **Depends on / conflicts with:** none.
- **If we skip it:** A regression in the parallel bit stitching is found only by the lab or by a user.

#### DEV-16 No memory test for the file output paths
- **Where:** `engine/tests/test_develop.cpp:L585-L691`
- **Kind:** missing test
- **Priority:** should
- **Confidence:** verified
- **What this is:** `develop_memory_12mp` limits the plain RGBA path to 26 B/px. The app saves photos through
  `encode_output` (JPEG, JXL, TIFF, with crop and resize).
- **Problem:** The paths with the largest buffers (TIFF 28 B/px, resize +36 B per output pixel today) have no
  limit. DEV-04, DEV-05 and DEV-12 can regress unnoticed.
- **Fix:** In the same test, run one JPEG request with `megapixels` set and one `Tiff16` request, print and bound
  the bytes per pixel.
- **Verify:** The extended test.
- **Depends on / conflicts with:** DEV-04, DEV-05, DEV-12.
- **If we skip it:** Memory of the real save path is not guarded.

#### DEV-17 Float sums in the resize are not vectorised; release has no LTO and `-O2`
- **Where:** `engine/CMakeLists.txt:L157-L164`; `engine/src/develop/output.cpp:L173-L191`
- **Kind:** speed
- **Priority:** nice
- **Confidence:** needs measurement
- **What this is:** `nlg_core` is built with `-O2` in debug (forced) and with the default of the Gradle release
  type. No `-ffast-math` (good for parity), no LTO, no `-O3`. Shaders are compiled with `glslc -O`. The debug
  build is not slow: only `jni.cpp` and the tests are `-O0`, and `jni.cpp` has no pixel loops.
- **Problem:** Without fast-math the compiler may not reorder a float sum, so `s += w[k] * line[…]` in the resize
  runs scalar: about 1.5 · 10⁹ multiply-adds for 50 MP → 12.5 MP. The convolution loops in `bokeh.cpp` are written
  as `d[x] += k * src[x]` and do vectorise.
- **Fix:** Rewrite the two resize loops in the same form as `convolve2`: outer loop over the taps, inner loop over
  the output pixels of the row (`d[x] += w * src[x]`), with the horizontal pass on de-interleaved or stride-3
  rows. No flag change. Do not add `-ffast-math`.
- **Verify:** `aspect_crop_and_size`, `encode_output_all_orientations` (results may differ in the last float bit:
  compare with a tolerance of 1 code value); time `encode_output` for 12 MP → 8 MP.
- **Depends on / conflicts with:** DEV-03, DEV-05 (same loops).
- **If we skip it:** The resize stays several times slower than it could be; total cost is well under a second.

#### DEV-18 The debug build compiles the engine for x86_64 as well
- **Where:** `core/engine/build.gradle.kts:L30`
- **Kind:** lean
- **Priority:** nice
- **Confidence:** likely (`engine/run_tests.sh` says macOS uses arm64-v8a; `devices/emulator-api37.json` is an old
  x86_64 report. I did not check which emulator image is installed.)
- **What this is:** Debug builds `arm64-v8a` and `x86_64`.
- **Problem:** Every debug build compiles the engine and libjxl twice. On the Mac the emulator and the Pixel are
  both arm64.
- **Fix:** Take the debug ABI list from a property in `local.properties` (default `arm64-v8a`), so a Windows
  machine can still add `x86_64`.
- **Verify:** `./gradlew :app:assembleDebug` builds one ABI; the app starts on the emulator.
- **Depends on / conflicts with:** none.
- **If we skip it:** Clean native debug builds take about twice as long.

---

### Checked and found in order (no finding)

- **Dither:** applied to every 8-bit path (`quantize8_dither`), after the tone curve, in code values. Fine part
  independent per channel, coarse part shared by the channels. Depends only on the pixel position, so strips and
  threads give the same bytes. TIFF 16 has no dither.
- **ICC:** primaries and D65 white of sRGB and Display P3 are correct, Bradford to D50, `chad` tag present,
  parametric curve type 3 has the sRGB numbers, header offsets and tag table are consistent. The pixel data use
  the same matrices (`srgb_to_space`), so tag and data agree. JXL sets P3 primaries with the sRGB curve.
- **JPEG encoder:** 4:4:4 default, 4:2:0 optional (docs/09 §3). Sizes not divisible by 8 or 16 repeat the edge
  pixel. Coefficient ranges fit the standard tables. Float AAN DCT, parallel per MCU row.
- **JPEG decoder (`jpegdec.cpp`):** segment lengths, SOS component count, Huffman index, DC size, AC index and the
  frame size (200 MP, tile limit) are checked. I found no out-of-bounds read or unbounded allocation.
- **Strips:** readback offsets and the last strip are correct; the dither and the readback do not depend on the
  strip height (test `develop_memory_12mp` compares bytes for four strip layouts).
- **Errors and device loss:** all Vulkan objects of `develop()` and of the GPU bokeh are owned by RAII types that
  leak on purpose when the device hangs. Exceptions (`bad_alloc`) are caught in `developer_api.cpp`. The engine
  writes no files in `develop()`; the encoded bytes go to the app.
- **CPU and GPU bokeh parity:** `bokeh_matches_lab` runs every case on both paths.
- **Cancellation:** `develop()` has no cancel. I did not check whether the app needs one.

### Known decisions I did not report

- Hard assignment of pixels to bokeh depth layers (docs/39 §17.6, patent review); the bands it causes are open
  with low priority in docs/38 round 9.
- Bokeh kernel radius at most 8 px (16 for fine masks), larger blur on a reduced grid with bilinear upscaling,
  "like the lab".
- No CPU bokeh fallback above 24 MP (`kBokehCpuFallbackMaxPx`).
- Bokeh only in the debug build (`NLG_BOKEH`, release in the USA).
- Strip size, per-strip wait and yield to the viewfinder (docs/38 §13, measured on the Pixel).
- Scene upload and render target in fp16 (docs/12 M3).
- Grain scale follows the film format and stays fixed under zoom (docs/09 §3.4, docs/14 §4.4).
- Darkroom bokeh uses the default film format (comment at `develop.cpp:L261-L262`); covered by the fix of DEV-02.
- JXL effort 5 (comment in `jxl.h`: about one second per 12 MP).
- libjxl and `nlg_core` built with `-O2` in debug (comments in `CMakeLists.txt`).
- No `-ffast-math` (parity with the lab).
- EXIF larger than 64 KB is dropped without an error (`jpeg.cpp:L271`); the app builds EXIF without a thumbnail,
  so this is not reachable today.

## Area KT: Kotlin/JNI glue, camera, darkroom, gallery

Line numbers are from commit `0032c1b`. No repository file was changed. Nothing was built or run.

### Read

Read fully:

- `engine/src/jni/jni.cpp`
- `core/engine`: `Viewfinder.kt`, `Developer.kt`, `DarkroomSession.kt`, `NlgEngine.kt`, `NativeLook.kt`, `EngineFeatures.kt`, `RecipeSettings.kt`, `gen/ModuleInputs.kt`
- `core/camera`: `ViewfinderCamera.kt`, `RawSampling.kt`, `RawCalibGrid.kt`, `RawOutput.kt`, `ResultsByTimestamp.kt`, `SimpleDng.kt`, `RawStatsCalc.kt`, `BurstPick.kt`, `FpsChoice.kt`, `CameraCapabilities.kt`, `CameraProbe.kt`, `CameraControls.kt`
- `core/media`: `DevelopService.kt`, `PhotoStore.kt`, `PhotoExport.kt`, `DngShading.kt`, `FilmPreviews.kt`, `ImageContainers.kt`, `TiffWriter.kt`, `DepthMap.kt`, `DepthEstimator.kt` (debug source set)
- `feature/viewfinder`: `ViewfinderController.kt`, `ViewfinderScreen.kt`, `Capture.kt`, `QualityControl.kt`, `QualityGovernor.kt`, `ViewfinderDepth.kt`, `DevelopForegroundService.kt`
- `feature/darkroom`: `DarkroomController.kt`, `SessionOwner.kt`, `DarkroomZoom.kt`, `DarkroomChanges.kt`
- Docs: docs/32 §6, §7, §7a, §8; docs/16 §6.4; docs/22 (viewfinder brightness part); docs/07 L40-L56; docs/08 §6 (ADPF lines)

Read in part (the sections named):

- `feature/gallery`: `GalleryScreen.kt` L155-L200, L355-L385, L535-L571; `PhotoViewer.kt` L98-L110, L215-L290
- `feature/darkroom/DarkroomScreen.kt` L125-L175, L200-L275
- `feature/viewfinder`: `LightFollower.kt` L60-L206, `Leftovers.kt` L1-L60, `FocusTracker.kt` (grep), `SimpleViewfinder.kt` and `ViewfinderOverlay.kt` (grep for state reads only)
- `core/media`: `Xmp.kt` L120-L142, `GDepth.kt` L1-L60 and outline
- `core/engine/gen/FilmSettingFields.kt` (skim), `core/settings/AppSettings.kt` (Resolution), `app/src/main/AndroidManifest.xml`
- `engine/src/core/developer_api.cpp` L195-L232, L476-L484 (to check one finding)

### Not read

The usage limit stopped the first pass. These files of my area were not read. They have no findings here, and that says nothing about their quality.

- `core/camera`: `HdrPolicy.kt`, `CompSettle.kt`, `AppliedComp.kt`, `EarlyExposure.kt`, `ExposureReport.kt`, `UnderFloor.kt`, `DeviceOrientation.kt`
- `core/media`: `ContactSheet.kt`, `ContactSheetLayout.kt`, `FilmBorders.kt`, `FilmBorderLayout.kt`, `Bokeh.kt`, `Recipe.kt`, `Roll.kt`, `RollService.kt`, `Exif.kt`, `DngImport.kt`, `ImageImport.kt`, `PendingExposures.kt`, `ExposurePose.kt`, `LookValues.kt`; rest of `Xmp.kt` and `GDepth.kt`
- `feature/viewfinder`: `PresetCarousel.kt`, `FilmState.kt`, `RollAndLong.kt`, `HdrPlanner.kt`, `DoubleExposure.kt`, `CameraGestures.kt`, `MotionTracker.kt`, `PresetFactory.kt`, `Factory*.kt`, `ViewfinderBokeh.kt`, `AutoFocusPicker.kt`, `LookMemory.kt`, `MyPresetsScreen.kt`, `PresetSharing.kt`, `ViewfinderMenu.kt`, and the small files; rest of `Leftovers.kt`, `SimpleViewfinder.kt`, `ViewfinderOverlay.kt`
- `feature/gallery`: `BorderSheet.kt`, `GalleryOrder.kt`; rest of `GalleryScreen.kt` and `PhotoViewer.kt`
- `feature/darkroom`: `MultiControls.kt`, `DarkroomImport.kt`, `FilmDefaults.kt`; rest of `DarkroomScreen.kt`
- `core/models/ModelStore.kt`, `app/MainActivity.kt`, `app/SecureCameraActivity.kt`, `app/LaunchRules.kt`
- Docs: docs/04, docs/12 §4, docs/18, docs/37, docs/38 (only grep hits were read), rest of docs/16 and docs/22
- No test file was read. I only listed the test folders of `core/camera` and `feature/darkroom`.

### Findings

#### KT-01 Darkroom session is closed without the engine lock
- **Where:** `core/engine/src/main/kotlin/app/nlg/core/engine/DarkroomSession.kt:L118-L124` (close), `L62-L67` (setModuleInputs); `engine/src/core/developer_api.cpp:L219-L222`; caller `feature/darkroom/.../SessionOwner.kt:L80`
- **Kind:** bug
- **Priority:** should
- **Confidence:** likely
- **What this is:** `close()` frees the native darkroom session. All other session methods take `synchronized(developer)` before they touch the GPU. `close()` takes only the session's own monitor.
- **Problem:** `nlg_darkroom_close` runs `delete r`. This frees the Vulkan objects of the session on the device that the `Developer` shares. Case: the user leaves the darkroom while a capture is in development on another thread (`DevelopService.develop`). Then the session is freed while the same Vulkan context records and submits. `FilmPreviews` is safe, because it closes inside `service.withEngine`. `SessionOwner.release` was not seen to do this. I did not read the destructors of the session members, so I cannot say which shared object (command pool, descriptor pool, queue) is hit.
- **Fix:** In `close()`, wrap `nativeClose(handle)` in `synchronized(developer)`, as the other methods do. Do the same in `setModuleInputs`, or add a comment there that the engine call only stores values.
- **Verify:** Instrumented test in `core/engine`: one thread runs `Developer.develop` in a loop, another opens and closes darkroom sessions. Run with the Vulkan validation layer (thread safety checks). No error may be reported.
- **Depends on / conflicts with:** none
- **If we skip it:** A rare crash or a device-lost error when the user leaves the darkroom during a development.

#### KT-02 Fixed sRGB tone curve has too few points near black
- **Where:** `core/camera/src/main/kotlin/app/nlg/core/camera/ViewfinderCamera.kt:L322-L333`, used in `controls()` `L347-L389`
- **Kind:** quality
- **Priority:** should
- **Confidence:** likely
- **What this is:** Where the camera has no preset sRGB curve (the Pixel, per the comment), the app sends its own curve with `TONEMAP_MODE_CONTRAST_CURVE`. The engine then decodes the viewfinder image with the exact sRGB formula.
- **Problem:** The curve has `min(maxPoints, 64)` points at equal distance. The first segment covers 0 to 1/63 = 0.0159 linear. sRGB is very steep there. If the camera interpolates linearly between points, x = 0.0031 gives 0.0259 instead of 0.040. The engine decodes this to 0.0020 instead of 0.0031. That is −35 % (−0.63 EV). At x = 0.008 the result is 0.0056 (−30 %). The second segment is about 3 % too dark. So viewfinder shadows below 1.6 % linear are darker than the photo from raw. The film toe makes this part visible. I did not prove that the HAL interpolates linearly. No test covers the points.
- **Fix:** Space the points unevenly: put about a third of them below 0.02, include the knee at 0.0031308, and keep the count at or below `maxPoints`. For example, equal steps in the encoded value instead of the linear value.
- **Verify:** New JVM test in `core/camera/src/test`: interpolate the points linearly, decode with the sRGB formula, and require an error below 1 % for x from 0.001 to 1. On the Pixel: compare the meter grid of a dark grey card between viewfinder and developed photo.
- **Depends on / conflicts with:** KT-03 (same request builder)
- **If we skip it:** Deep shadows in the viewfinder stay up to 0.6 EV darker than in the photo.

#### KT-03 Camera edge sharpening is not switched off for the viewfinder stream
- **Where:** `core/camera/src/main/kotlin/app/nlg/core/camera/ViewfinderCamera.kt:L347-L389`; `docs/07-live-preview.md:L48`
- **Kind:** quality
- **Priority:** should
- **Confidence:** likely
- **What this is:** `controls()` sets the keys of each capture request. docs/07 says the viewfinder stream runs with edge sharpening off and minimal noise reduction.
- **Problem:** The code sets the tone curve and video stabilization only. A search for `EDGE_MODE` and `NOISE_REDUCTION` in `core` and `feature` finds nothing. The preview template defaults to `EDGE_MODE_FAST`. So the ISP sharpens the viewfinder image, and the film's own sharpness and adjacency effects come on top. The photo is developed from raw and has no ISP sharpening. Case: a dark branch against the sky shows bright halos in the viewfinder that are not in the photo.
- **Fix:** In `controls()`, set `EDGE_MODE_OFF` if `EDGE_AVAILABLE_EDGE_MODES` lists it. Set `NOISE_REDUCTION_MODE_MINIMAL` if listed, else leave the default. Raw output is not changed by these keys.
- **Verify:** On the Pixel: viewfinder screenshot of a high-contrast edge before and after. Check the frame time in `viewfinder.stats()`, because the ISP mode can change the camera's frame rate.
- **Depends on / conflicts with:** KT-02
- **If we skip it:** The viewfinder shows edge halos and a sharpness that the photo does not have.

#### KT-04 Detail tile of the darkroom is 6.25 times the box area, not 2.5 times
- **Where:** `feature/darkroom/src/main/kotlin/app/nlg/feature/darkroom/DarkroomController.kt:L249-L253, L353`; box size in `DarkroomScreen.kt:L206`
- **Kind:** speed
- **Priority:** should
- **Confidence:** verified
- **What this is:** When the user zooms in, the darkroom renders a tile at full resolution 200 ms after each change.
- **Problem:** The comment says "2.5 times the area". The code multiplies width and height each by `DETAIL_COVER = 2.5f`. That is 6.25 times the area. With a box of about 1344 × 900 to 1080 px, the tile is 3360 × 2250 to 2700 px, so 7.5 to 9 MP. Each slider stop renders this at full quality. It also needs a 36 MB buffer, a bitmap, and a rotated copy. At zoom 8 the visible part is about 0.17 MP.
- **Fix:** Use √2.5 ≈ 1.58 per side to match the comment. Better: size the tile from the visible region with a margin of 25 % per side.
- **Verify:** New JVM test in `feature/darkroom/src/test` for the tile size function (extract it first). On the device: time from slider stop to sharp tile, before and after.
- **Depends on / conflicts with:** KT-05
- **If we skip it:** Each sharp tile costs about 2.5 times the GPU time and memory that the design intended.

#### KT-05 Darkroom allocates new bitmaps for every render
- **Where:** `feature/darkroom/src/main/kotlin/app/nlg/feature/darkroom/DarkroomController.kt:L163-L169, L212`
- **Kind:** memory
- **Priority:** should
- **Confidence:** needs measurement
- **What this is:** Each preview render copies the engine pixels into a bitmap for Compose.
- **Problem:** Each render calls `Bitmap.createBitmap` (1360 × 1024 × 4 ≈ 5.6 MB, up to 7.7 MB). For orientations other than 1 it also makes a rotated copy. Old bitmaps are not recycled. A slider drag makes about 10 to 30 renders per second. That is 50 to 300 MB of native allocation per second, freed only by the GC. On mid-range devices this causes GC pauses during the drag.
- **Fix:** Keep two mutable bitmaps of the session size and swap them (double buffer). Rotate at draw time with `graphicsLayer` or a matrix instead of a rotated copy.
- **Verify:** Android Studio memory profiler or `dumpsys meminfo` during a 10 s slider drag: native heap growth and GC count, before and after.
- **Depends on / conflicts with:** KT-04
- **If we skip it:** Slider drags in the darkroom stutter on devices with little memory.

#### KT-06 Closing the camera blocks the main thread for up to 4 s
- **Where:** `core/camera/src/main/kotlin/app/nlg/core/camera/ViewfinderCamera.kt:L1352-L1370`; `feature/viewfinder/.../ViewfinderController.kt:L1114` (stopCamera) and its callers `switchCamera`, `surfaceDestroyed`, `cameraFailed`, `release`
- **Kind:** speed
- **Priority:** should
- **Confidence:** needs measurement
- **What this is:** `stopCamera()` closes the camera when the user switches the lens or leaves the screen.
- **Problem:** The comment says the call does not wait. But `close()` calls `session.close()`, `device.close()`, `thread.join(2_000)` and `previewThread.join(2_000)`. All callers run on the main thread. `CameraDevice.close()` alone often takes 100 to 300 ms. If a frame hangs in the GPU, the joins add up to 4 s. Above 5 s Android reports an ANR.
- **Fix:** Move the close to the camera's own handler thread or a single-thread executor. The next `startCamera` must wait for the end of that close. `surfaceDestroyed` must still detach the surface before it returns, so only the camera part may move.
- **Verify:** Perfetto trace or `StrictMode`/`Choreographer` frame log during 20 lens switches: longest main-thread block before and after.
- **Depends on / conflicts with:** KT-07
- **If we skip it:** Lens switch and leaving the viewfinder freeze the UI for a moment, and can cause an ANR when the GPU hangs.

#### KT-07 Hint session can be closed while the preview thread still reports to it
- **Where:** `feature/viewfinder/src/main/kotlin/app/nlg/feature/viewfinder/QualityControl.kt:L32, L97-L108`; `ViewfinderCamera.kt:L1366-L1370`
- **Kind:** bug
- **Priority:** nice
- **Confidence:** likely
- **What this is:** `hints` holds the ADPF session. The main thread writes it. The thread `nlg-preview` reads it for every frame.
- **Problem:** The field is not `@Volatile`, and close and report are not synchronized. Case: `previewThread.join(2_000)` times out because a frame hangs. Then `stopHints()` closes the session on the main thread. The preview thread wakes up and calls `reportActualWorkDuration` on the closed session. This throws `IllegalStateException` on that thread or uses a freed native object.
- **Fix:** Mark `hints` as `@Volatile`. Put close and report under one small lock, or catch the exception in the report and drop the session there.
- **Verify:** JVM test with a fake session that throws after close: report after close must not throw.
- **Depends on / conflicts with:** KT-06
- **If we skip it:** A very rare crash on the preview thread after a hung frame.

#### KT-08 Large outputs go through Java-heap buffers several times
- **Where:** `core/engine/.../Developer.kt:L112, L118-L134`; `DarkroomSession.kt` (`pixels`, `detailBuffer`); `core/media/.../DevelopService.kt:L94, L377-L383, L538`; `Xmp.kt:L120-L142`; `ImageContainers.kt:L16-L29, L57-L66`
- **Kind:** memory
- **Priority:** should
- **Confidence:** likely
- **What this is:** The engine writes the developed image into a direct `ByteBuffer`. Kotlin then adds metadata and writes the file.
- **Problem:** On Android, `ByteBuffer.allocateDirect` is backed by a non-movable `byte[]` on the Java heap. It counts against the heap limit. The manifest has no `largeHeap`. A 4080 × 3072 output needs 50 MB (RGBA for WebP) or 75 MB (TIFF 16 bit). The WebP path then holds the 50 MB buffer and a 50 MB bitmap at the same time. `ImageContainers.webp` copies the encoded file about four times (`copyOfRange` per chunk, the stream, `toByteArray`, the array concatenation). The JPEG path copies the encoded file two to three times (`insertIntoJpeg`, `GDepth.embed`). On a device with a 256 MB heap limit, a TIFF export while the gallery cache (48 MB) is full can fail with `OutOfMemoryError`.
- **Fix:** Smallest step: in `ImageContainers.webp` and `Xmp.insertIntoJpeg`, write header, metadata and image data straight to the output stream instead of building new arrays. Next step: let the engine write RGBA into a locked `Bitmap` (`AndroidBitmap_lockPixels`), and let it write TIFF to a file descriptor.
- **Verify:** Instrumented test that develops a 4080 × 3072 photo to TIFF and WebP and logs `Runtime.totalMemory() - freeMemory()` at the peak. Existing container tests must stay green.
- **Depends on / conflicts with:** none
- **If we skip it:** Exports at full size keep a peak of 100 to 150 MB on the Java heap and can fail on small devices.

#### KT-09 Photo viewer never shows more than 2400 px, but zooms to 5 times
- **Where:** `feature/gallery/src/main/kotlin/app/nlg/feature/gallery/PhotoViewer.kt:L231-L232, L240`
- **Kind:** quality
- **Priority:** should
- **Confidence:** verified
- **What this is:** The viewer decodes each photo to a long side of 2400 px and lets the user zoom to 5 times.
- **Problem:** The developed photo is up to 4080 px wide. On a screen 1344 px wide, zoom 5 shows 6720 px. Above about 1.8 times the user sees an upscaled 2400 px image, not the real pixels. So the user cannot judge grain and sharpness in the viewer. Both are the point of this app.
- **Fix:** When the zoom of the active page goes above about 1.7, decode this one photo at full size (or the visible region with `BitmapRegionDecoder`) and swap it in. Free it when the page changes. Keep 2400 px for all other pages.
- **Verify:** Manual check on the emulator with a test chart photo: at zoom 5 single grain clumps are distinct. Check memory: only one full-size bitmap lives at a time.
- **Depends on / conflicts with:** none
- **If we skip it:** Grain and fine detail cannot be checked in the app, only in another viewer.

#### KT-10 ADPF target equals the whole frame interval
- **Where:** `feature/viewfinder/src/main/kotlin/app/nlg/feature/viewfinder/QualityControl.kt:L88, L103`; work time measured in `ViewfinderController.kt:L929-L943`
- **Kind:** speed
- **Priority:** nice
- **Confidence:** needs measurement
- **What this is:** The hint session tells the system how long a frame may take, so the system picks the CPU clock.
- **Problem:** The target is `1e9 / fps`, so 33.3 ms at 30 fps. The reported work includes `viewfinder.frame`, which waits for the GPU. With a target equal to the interval, the system clocks down until frames take 33 ms. Any small delay then misses the next camera frame, and `acquireLatestImage` drops it.
- **Fix:** Use about 80 % of the interval as target (26 ms at 30 fps).
- **Verify:** On the Pixel, 60 s viewfinder: dropped frames from `viewfinder.stats()` and battery current, at 100 % and 80 % target.
- **Depends on / conflicts with:** none
- **If we skip it:** Some dropped frames under light load that a small slack would avoid.

#### KT-11 Raw calibration allocates many small arrays every second
- **Where:** `core/camera/src/main/kotlin/app/nlg/core/camera/RawCalibGrid.kt:L85, L98`; `RawSampling.kt:L69-L93`; cadence `ViewfinderCamera.kt:L693-L698, L1422`
- **Kind:** speed
- **Priority:** nice
- **Confidence:** needs measurement
- **What this is:** Once per second the app builds a small grid from a raw frame, to match the viewfinder to the raw. This never stops while the viewfinder runs.
- **Problem:** `compute` allocates a `DoubleArray(3)` per sampled quad and calls a boxed lambda `(Int, Double, Double) -> Float` for shading. That is about 196,000 arrays per second at 12 MP and about 786,000 at 50 MP. `calibSample` also copies 6 to 25 MB of rows per second on the camera thread, under the ring lock, though only every 8th column pair is used.
- **Fix:** Reuse one `DoubleArray(3)` outside the loop. Make the shading parameter a `fun interface` with primitive types. In `calibSample`, read only the needed pixels from the plane buffer by absolute index instead of copying whole rows.
- **Verify:** `RawCalibGridTest.kt` must stay green with the same values. Allocation count for one `compute` call in a JVM test or the profiler.
- **Depends on / conflicts with:** none
- **If we skip it:** A small, steady GC and CPU load in the viewfinder at 50 MP.

#### KT-12 Viewfinder depth loop runs back to back (debug build only)
- **Where:** `feature/viewfinder/src/main/kotlin/app/nlg/feature/viewfinder/ViewfinderDepth.kt:L66-L116`; `core/media/src/debug/kotlin/app/nlg/core/media/DepthEstimator.kt:L44-L72, L104`
- **Kind:** speed
- **Priority:** nice
- **Confidence:** likely
- **What this is:** With bokeh or a depth-reading module on, the viewfinder estimates depth with a model. The release build has a stub and no model.
- **Problem:** On the CPU one estimate takes about 550 ms with 4 threads (`setNumThreads(4)`). The loop starts the next one at once. `DEPTH_HZ = 10` never limits, because the work is slower than 100 ms. So four cores are busy all the time and compete with the thread `nlg-preview`. Each estimate also allocates a new result array and a scaled bitmap.
- **Fix:** Add a pause equal to the last estimate time (50 % duty), and use 2 threads on the CPU path. Skip the estimate when `MotionTracker` reports a steady phone and the last map is younger than 2 s.
- **Verify:** Debug build on the emulator: frame time from `viewfinder.stats()` with depth on, before and after.
- **Depends on / conflicts with:** none
- **If we skip it:** Only the debug build loses frames and battery when depth is on.

#### KT-13 JNI: exceptions and non-UTF-8 text can cross the boundary
- **Where:** `engine/src/jni/jni.cpp:L397` (`module_inputs_from_java`), `L484` (`exif_bytes.resize`), `L633` (`rgb`), `L741` (`icc`), `L159`, `L211` (`NewStringUTF` result not checked), and all places that pass an engine message to `NewStringUTF`
- **Kind:** bug
- **Priority:** nice
- **Confidence:** likely
- **What this is:** The JNI layer copies Java arrays into `std::vector` and returns engine error texts as Java strings.
- **Problem:** The vector allocations sit outside the engine's `guarded` wrapper. A `std::bad_alloc` there leaves through a JNI function and ends the process with `std::terminate`. Engine messages can hold file paths or user preset names. `NewStringUTF` expects Modified UTF-8. A 4-byte character (an emoji in a preset name) aborts under CheckJNI, which is on in the debug build.
- **Fix:** Wrap these blocks in `try { } catch (...)` and return the error code or throw a Java exception. Build message strings with a helper that replaces bytes that are not valid Modified UTF-8, or build them with `String(byte[], "UTF-8")`.
- **Verify:** Instrumented test: develop with a pack path that holds an emoji and is missing on disk. The call must return a Kotlin error, not abort.
- **Depends on / conflicts with:** none
- **If we skip it:** A hard abort instead of an error message in rare cases (low memory, emoji in a name, debug build).

#### KT-14 Raw statistics use one black level for all four channels
- **Where:** `core/camera/src/main/kotlin/app/nlg/core/camera/RawSampling.kt:L155-L156`
- **Kind:** quality
- **Priority:** nice
- **Confidence:** verified
- **What this is:** `statsOf` computes the raw histogram that drives the HDR choice.
- **Problem:** It reads `getOffsetForIndex(0, 0)` and uses it for all four CFA channels. It also uses the static white level. `blackOf` in the same area already reads `SENSOR_DYNAMIC_BLACK_LEVEL` per channel. On a sensor with channel offsets that differ by 4 of 1023 counts, the darkest bins shift by about 0.4 % of the range. This can move the shadow share that decides between single frame and series.
- **Fix:** Call the existing `blackOf` for the per-channel values, and use `SENSOR_DYNAMIC_WHITE_LEVEL` when present.
- **Verify:** Extend `RawStatsCalcTest.kt` with a case of unequal channel offsets.
- **Depends on / conflicts with:** none
- **If we skip it:** The HDR choice is slightly off on sensors with unequal black levels. The Pixel is probably not affected.

#### KT-15 Gallery re-reads every recipe after each development
- **Where:** `feature/gallery/src/main/kotlin/app/nlg/feature/gallery/GalleryScreen.kt:L169-L181`
- **Kind:** speed
- **Priority:** nice
- **Confidence:** needs measurement
- **What this is:** The gallery list is rebuilt when a development ends.
- **Problem:** Each rebuild reads and parses the recipe JSON of every photo. With 2,000 photos, "develop all" for 50 photos does 100,000 file reads and JSON parses. This runs on `Dispatchers.IO`, so the UI does not block, but it costs battery and delays the new tile.
- **Fix:** Cache `Shot` by file name plus recipe `lastModified`. Re-read only the entries whose time stamp changed.
- **Verify:** Log the rebuild time with 2,000 dummy recipes in a JVM test or on the emulator, before and after.
- **Depends on / conflicts with:** none
- **If we skip it:** Large libraries make "develop all" slower than needed.

### Known decisions I did not report

- Merge and development run at the same time (`Capture.kt:L162-L170`): measured decision of 2026-11-17 at 12 MP. Peak memory at 50 MP was not measured; I have no failing case.
- Raw ring buffer at full size and 30 fps (≈ 750 MB/s): documented in docs/19 and docs/32 §7 with a throttle plan.
- Raw statistics once per second, only with HDR automatic: docs/32 §7.
- Viewfinder linearizes with sRGB while the ISP curve is steeper: docs/22 names this limit. KT-02 is about the point spacing of the app's own curve, which the docs do not cover.
- One thread `nlg-preview` for the viewfinder image, apart from the camera thread: docs/38, measured (88 gaps → 2).
- Hint session reports real work time: docs/32 §6. KT-10 only questions the target value.
- `DngShading` applies a cached gain map of another shot to old photos: documented in docs/04 §3.
- `captureDngImpl` replaces the raw listener (`ViewfinderCamera.kt:L1269-L1271`): only used without ZSL, so no ring exists.
- Full-size viewer bitmaps are never recycled (`PhotoViewer.kt:L103-L105`): comment explains that the pager may still draw them.
- Depth map file uses truncating float16: error below 0.1 %, fine for relative depth.
- Checked and fine: no allocation in the per-frame callback; zero-copy `HardwareBuffer` path; images closed in `finally`; DNG writes on `Dispatchers.IO`; provisional recipe with fsync and rename; MediaStore pending → recipe → publish order; foreground service start/stop order and time-out handling; darkroom proxy size equals the box; slider changes conflated by `collectLatest`; gallery thumbnails decoded at tile size on IO with a 48 MB cache.
