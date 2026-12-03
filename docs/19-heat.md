# 19 – Heat and Power Consumption of the Viewfinder

Plan dated 03.11.2026. Reason: On the Pixel 11 Pro the phone gets warm quickly with the viewfinder open. After about an hour of testing it reported the thermal state SEVERE. One viewfinder frame then took 110–180 ms (6–9 fps).

## 1. What runs today while the viewfinder is open

| Component | Load | Today when hot |
|---|---|---|
| Raw ring buffer (zero shutter lag, docs/04 §3) | full raw images (Pixel: 4080 × 3064, 16 bit) at 30 fps into the ImageReader, ≈ 750 MB/s memory traffic. Every 15 frames the CPU computes a statistic | runs unchanged |
| Film preview (docs/07, 08) | Vulkan pass per frame with halation and adjacency effects | quality controller: MODERATE → step down, SEVERE → L3 |
| Frame rate | 30 fps while operating, 15 fps after 10 s at rest (`IdleRate`) | unchanged |
| Face detection FULL (docs/18 §7) | in the camera's image processor (face model), results 10× per second | unchanged |
| Scene light | rebake at > 10 mired deviation, at most every 2 s | unchanged |
| Pre-baking (docs/17) | briefly while swiping | SEVERE: off |

## 2. Measure first

Use the Pixel via cable. Keep the viewfinder open for 3 minutes on a fixed scene, with the phone still. Switch off one component at a time. The switches exist only for the measurement and use `adb shell setprop`:

1. everything on (baseline)
2. without ring buffer
3. without film preview (preview "Aus" (off))
4. without face detection ("Nur Mitte" (center only))
5. 15 instead of 30 fps

Measured:
- Battery current: `dumpsys battery`, `/sys/class/power_supply/battery/current_now`, averaged every second
- Skin temperature and thermal state: `dumpsys thermalservice`
- Frame time from `Stats`

Result: milliamperes per component. The result shows which measures are worthwhile.

## 3. Possible measures (choose after the measurement)

- **Throttle the ring buffer:** capture raw only in every second or third frame (repeating burst of requests with and without a raw target). The series then takes longer: 6 frames in 0.4–0.6 s instead of 0.2 s. There is more motion between the frames, and the merge aligns them. When the viewfinder rests, the app drops the ring entirely. The ring comes back immediately on operation. A photo without a ring then comes as a single capture with some shutter lag.
- **Rest earlier and deeper:** go to 15 fps already after 5 s. Go to 10 fps after 30 s without motion of the phone (gyroscope).
- **Thermal levels for the camera also:**
  - MODERATE: ring throttled, faces only every 6th frame
  - SEVERE: ring off, 15 fps, face detection SIMPLE instead of FULL
  - A hint in the viewfinder says that the camera works throttled.
- **Ring statistics less often:** compute them every second instead of every 0.5 s, and only when the HDR choice is on automatic.
- **Scene light:** rebake only if the light holds for longer than 2 s (today a deviation suffices).

## 4. Targets

- Viewfinder open for 10 minutes, room temperature: thermal state at most LIGHT. Frame rate while operating: 30 fps.
- Current at viewfinder rest at least one third below the baseline.
- Shutter lag during operation unchanged (ring active). After rest, shutter lag at most the time of a single frame.
