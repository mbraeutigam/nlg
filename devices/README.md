# Device Reports

Capability reports of the cameras (docs/04 §2, docs/12 M1), generated in the app under "Kamera-Bericht" (camera report).
The app stores them under `Android/data/de.mb.nlg.dev/files/reports/` (debug build); retrieve them with

```bash
adb pull /sdcard/Android/data/de.mb.nlg.dev/files/reports/ devices/
```

| File | Device | Tier | Note |
|---|---|---|---|
| `emulator-api37.json` | Android emulator, API 37 | B | Back camera: virtual 3D scene, front camera with raw (tier A); only for testing the pipeline |
| `camera-google-pixel-11-pro.json` | Pixel 11 Pro (grizzly), Android 17 | A | Back camera logical, made of 3 modules (0.5× / 1× / 4.3×, range 0.51–30×), raw 4080×3064 at 30 fps; front camera with raw 3440×2448 (0.9× / 1×). Report created with camera permission (without it, color matrices and focus distance are missing) |
