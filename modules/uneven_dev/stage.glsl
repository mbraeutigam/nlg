// Uneven development: factor k on the density per layer (more or less development acts on the developed density).
// Position on the film: q = (px − output size / 2) · µm per pixel, in µm from the frame center. The frame is the centered
// crop (frame_w, frame_h) of the output image; the viewfinder shows the camera image rotated (portrait surface), then the
// crop fractions swap axes (orientation of the scene texture differs from that of the output).
// Mottle: value noise on a grid of the mottle size plus an octave at 1/2.3 of it, turned by 37° (half weight),
// k += 0.15 · mottle · (2n − 1).
// Surge marks: from both long edges of the frame, k += 0.25 · surge · exp(−e / L) with e = distance from the edge (µm);
// tongues opposite the perforations (pitch 4.75 mm): L = 600 + 1400 · c² µm, c = ½ + ½ · cos(2π · s / 4750 µm), s along
// the edge. Randomness: integer hash (lowbias32, Chris Wellons, hash-prospector, Unlicense), the same in the lab.
// mod_uneven_dev[0] = (on, mottle, surge, mottle size (µm)), [1] = (frame_w, frame_h, 0, 0)
const float UNEVEN_DEV_MOTTLE = 0.15;
const float UNEVEN_DEV_SURGE = 0.25;
const float UNEVEN_DEV_PITCH = 4750.0;  // perforation pitch of 135 film (µm)

vec3 uneven_dev_negative_density(vec3 dens, vec3 log_h, vec2 px) {
    vec2 fr = frame_turned(f.mod_uneven_dev[1].xy);
    vec2 q = (px - 0.5 * f.geo.xy) * f.geo.z;
    vec2 hf = 0.5 * f.geo.xy * fr * f.geo.z;  // half extents of the frame (µm)
    float k = 1.0;
    if (f.mod_uneven_dev[0].y > 0.0) {
        vec2 m = q / f.mod_uneven_dev[0].w;
        vec2 m2 = 2.3 * vec2(0.8 * m.x - 0.6 * m.y, 0.6 * m.x + 0.8 * m.y);  // turned by 37° against the grid
        float n = (value_noise(m, 5u) + 0.5 * value_noise(m2, 7u)) / 1.5;
        k += UNEVEN_DEV_MOTTLE * f.mod_uneven_dev[0].y * (2.0 * n - 1.0);
    }
    if (f.mod_uneven_dev[0].z > 0.0) {
        bool wide = hf.x >= hf.y;
        float e = max(wide ? hf.y - abs(q.y) : hf.x - abs(q.x), 0.0);
        float c = 0.5 + 0.5 * cos(6.2831853 * (wide ? q.x : q.y) / UNEVEN_DEV_PITCH);
        k += UNEVEN_DEV_SURGE * f.mod_uneven_dev[0].z * exp(-e / (600.0 + 1400.0 * c * c));
    }
    return dens * k;
}
