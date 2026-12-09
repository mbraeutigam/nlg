# Module "haze": Atmospheric haze

Aerial perspective: the air between the camera and a distant object attenuates the object's light and adds scattered
light (airlight). Distant parts of the landscape become paler, brighter and bluer. Hook `scene.light`, order 10, on the
light after the lens.

- Koschmieder's law per channel of linear sRGB: L = L0 · T + A · (1 − T), T = exp(−β_c · d).
- Distance with a depth map: the module reads `scene.depth` (`depth_when: density`, relative inverse depth, 1 = near, 0 = far, docs/46 §5.3). Then d = 1 / max(z, 0.1): the nearest object has d = 1, the sky has d = 10. The app estimates the depth while `haze.density` is not 0. The release build has no depth estimation, so there the module always uses the horizon model.
- Without a depth map (negative value of `scene_depth`) the distance comes from a flat ground below a horizon line y_h (`horizon`, height
  in the upright image crop, 0 top … 1 bottom) with a soft band: d = (1 − y_h) / sqrt((a · (y − y_h))² + s²), s = SOFT =
  0.1 (half width of the haze band), a = 1 below the horizon and UP_FALLOFF = 0.5 above it. The numerator is at least
  0.05. d is about 1 at the bottom edge of the crop, largest ((1 − y_h) / 0.1) at the horizon and smaller again towards
  the top. There is no hard edge at the horizon and no clamp.
- Up direction: the film pass runs on the unrotated sensor image, the photo is turned upright only at the output. The
  module therefore has the input `orientation` (EXIF code 1, 3, 6, 8, default 1; other values act as 1). `pack_haze`
  computes y = cx · p.x + cy · p.y + c from the orientation and the crop (`frame_w`, `frame_h`, uniform `mod_haze[3]`).
  The development sets the input from the EXIF orientation of the scene, the viewfinder from the hold of the phone
  (`DeviceOrientation.exif`).
- Wavelength dependence: β_c = density · (550 / λ_c)^k with λ = 610, 550, 465 nm for red, green, blue. k = 4 is Rayleigh
  scattering by molecules, smaller k approaches the neutral scattering of larger particles (fog, k = 0). The blue of
  distant haze comes only from this β.
- Airlight A: its color is the white of the scene light (`PreviewTables::scene_white_xyz` from the pack illuminant for
  photos; D65 in the viewfinder, where the camera image is already white-balanced, and for tables loaded from a folder).
  Luminance Y = 0.18 · 2^airlight. Reference: middle grey of the scene units. Scene Y 0.18 exposes the film to its
  middle grey at EV 0 (h_white is defined with this 0.18 in the pack). The read name `exposure.reference`
  (`f.expo.y`) is not used: it holds log10 h_white + EV · log10 2 and mixes the film speed and the exposure correction
  into it. The haze is part of the scene and must not change with the film or the exposure correction.
- Limit: without a depth map, scenes without a horizon get a wrong distance. With a depth map the distance follows the estimated scene; its quality is that of the depth estimation.

| Control | Default | Meaning |
|---|---|---|
| `haze.density` | 0 | Extinction β per unit of distance (0 = off, up to 0.5) |
| `haze.horizon` | 0.45 | Height of the horizon in the image crop (0 top … 1 bottom) |
| `haze.blue` | 1.5 | Exponent k of the wavelength dependence (0 … 4) |
| `haze.airlight` | 1.5 EV | Brightness of the airlight over middle grey of the scene (−3 … 5 EV); its color is that of the scene light |
| input `orientation` | 1 | EXIF orientation (1, 3, 6, 8) that sets the up direction; not a control, set by the development and the viewfinder |

- The module reads only its own position and the light at the image point; earlier changes (light sources) are hazed
  like the scene.
- Viewfinder: same computation (`viewfinder: same`).
- Tests: `test_haze.py`, parity cases `haze`, `haze_portrait` (orientation 6, `frame_w` 0.9) and `haze_depth` (density 0.15, horizon 0.4, blue 2.0, airlight 1.0, `depth` 0.9).

## Source and License

Visibility law of H. Koschmieder (1924, "Theorie der horizontalen Sichtweite") and the wavelength dependence of the
scattering by small particles of Lord Rayleigh (J. W. Strutt, 1871), textbook knowledge in the public domain. The soft
band shape (SOFT, UP_FALLOFF) and the ground plane distance model are own simple assumptions; the airlight takes the
color of the scene light. Depth-based fog is known from classic computer graphics (e.g. OpenGL 1.0 fog, 1992). Method implemented independently, no code or
text taken over. The code of the module is the project's own code and is under the repository's license.
