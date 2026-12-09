# 37 – Downloadable Models (Depth)

As of 8.11.2026. For every capture, the app stores an estimated depth map. It downloads a model for this on tap.

**Basis:** docs/35 (K6, bokeh in the darkroom), docs/36 (compliance, licenses)

## 1. Goal

- Store depth for every capture, for later bokeh in the darkroom (docs/35 K6).
- Setting "Tiefe speichern" (store depth): on by default. It is in the Pro settings under "Fotos" (photos).
- The Pixel 11 Pro provides no depth image from the camera (no `DEPTH_OUTPUT`). A model therefore estimates the depth.

## 2. Decisions of the user (8.11.2026)

1. Model: Depth Anything V2 Small (Apache-2.0, docs/36). We converted it ourselves.
2. The model is not in the APK (size on the Play Store). It is a release asset in a separate public repo `mbraeutigam/nlg-models`. The app repo stays private.
3. The internet permission serves only this download and only on tap.
4. We adjusted the privacy text.

9.11.2026: License principle of the user: only models under MIT, Apache or ISC (free, also commercially). Depth Anything V2 Small (Apache-2.0) meets this. docs/36 documents the origin of the training data. It is no reason for exclusion.

## 3. Conversion

- Script: `lab/tools/convert_depth.py`.
- Separate environment `lab/cache/convert-venv` (torch, litert-torch, ai-edge-quantizer, opencv-python-headless). It has approx. 1.6 GB and runs on the Mac only.
- Sources under `lab/cache/dav2`, output under `lab/out/models/`. Neither is in the repo.
- Input 1×518×518×3 (NHWC, RGB, ImageNet normalization), output 1×518×518 relative inverse depth (larger = closer).
- Weights dynamically quantized to int8, activations float32. File size 27.3 MB.
- Check values: correlation with the float version 0.9999, mean normalized deviation 0.2 %.

## 4. App

Module `core/models`:
- **`ModelStore`:**
  - fixed location `https://github.com/mbraeutigam/nlg-models/releases/download/depth-v1/depth_anything_v2_small.tflite`
  - size and SHA-256 fixed in the code
  - follows redirects, can be canceled, downloads into a `.part` file
  - stores the model in `files/models`

Module `core/media`:
- **`DepthEstimator`:** LiteRT, 4 threads, input stretched to 518×518.
- **`DepthMap`:** file `<capture>.depth` next to the DNG.
  - Header: "NLGD", version u16, width u16, height u16, kind u8 = 1.
  - Then float16, little endian, 1 = near, 0 = far.
- **Depth for the modules:** The depth map also serves the modules of the film shader that read `scene.depth` (first user: `haze`, docs/46 §5.3). The app estimates the depth only when needed: for the bokeh or while such a module is on (`ModuleDepth.needed(recipe.settings)`), in `DevelopService` and in `Leftovers.open`. In the viewfinder, `ViewfinderDepth` runs the estimation loop in the same cases. Development and darkroom pass the path of the `.depth` file as `"depth"` in the adjust JSON; a missing map only logs a warning. Depth estimation exists only in the debug build, so in the release build the modules run without depth.
- **Depth in the JPEG:** debug build only (`EngineFeatures.BOKEH`) and JPEG output only (not JPEG XL or WebP). Whenever a `.depth` sidecar exists for the capture, the JPEG gets the map as GDepth XMP (`GDepth.kt`, used in `DevelopService`: `withDepth`, `finish`). After a later estimate without a new development ("Tiefe speichern" setting, darkroom button "Tiefe berechnen") `embedDepthInPublished` rewrites the published JPEG in place, under the development lock.
  - Format: GDepth (Google depth map metadata, 2014, spec under CC BY 4.0). The main XMP packet (the `nlg:` packet) gets `xmlns:GDepth`, `GDepth:Format="RangeInverse"`, `GDepth:Near="1"`, `GDepth:Far="100"`, `GDepth:Mime="image/png"` and `xmpNote:HasExtendedXMP=<GUID>`.
  - The depth is a 16-bit greyscale PNG (own encoder, Deflate). It is base64 in `GDepth:Data` in an extended XMP packet (XMP spec part 3, APP1 `http://ns.adobe.com/xmp/extension/`, chunks of at most 65,400 bytes, GUID = MD5 of the extended packet, uppercase hex).
  - Values: stored d_n = 1 − r (r = relative inverse depth, 1 = near). With `RangeInverse` the inverse depth is linear in d_n. Near and Far are only a scale: the depth is relative, not in meters. The map is upright and cropped like the developed image. Size: about 200 to 400 KB.
  - Deliberately not written: Dynamic Depth (patent US 11,949,848 B2, until 2040) and the original image `GImage:Data` (US 12,052,409 B2 claims a file with original, depth map and effect image), see docs/39.
  - Readers: ExifTool and Depthy (MIT). Google Photos is not verified.
  - Test: `GDepthTest`.
- **`DevelopService`:** computes the depth in the background after developing, once per capture, from the developed image (at most 1024 px). When the user deletes a photo (`PhotoStore.delete`), the app deletes the file.

Settings:
- Row "Tiefenmodell" (depth model) with download, progress, cancel and delete.
- "Über NLG" (about NLG) names the model.

## 5. Release package

`lab/out/models/release/` contains the model, `LICENSE`, `NOTICE`, `README.md` and `SHA256SUMS`.

Steps for the user:
1. Create the public repo `nlg-models`.
2. Upload the release `depth-v1` with these files.

## 6. Tests

- JVM: `DepthMapTest` (format, float16, foreign file, path).

## 7. Open

- Measure the compute time on the Pixel (approx. 45 GMAC at 518×518). If needed, use a smaller input size of 392 or a GPU delegate.
- Device test: download and depth.
- We defer hardware depth (DEPTH16). The Pixel does not provide it, and we cannot check the alignment without a test device.
- Depth for older photos: implemented on 9.11.2026 (button "Tiefe berechnen" (compute depth) in Pro mode, `DevelopService.computeDepth`). Not tested on the device.
- Bokeh wave K6 (docs/35): the photo part is in the darkroom since 9.11.2026 (docs/03 §4.4). The rest is open.
