// True solarization: above the turnover t the effective log exposure falls again (H&D curve beyond its maximum).
// Per layer d = log_h − t, t = log10(0.18 · h_white) + threshold · log10 2 (film middle grey at EV 0, from pack).
// Smooth fold sp(d) = 0 (d ≤ −w), (d + w)² / (4w) (|d| < w), d (d ≥ w), w = one stop; log_h' = log_h − 2 · amount · sp.
// amount 1: mirror t − d above t + w; 0.5: plateau; below t − w unchanged.
// mod_solarization[0] = (on, amount, t, 0)
const float SOLARIZATION_W = 0.30103;  // half width of the turnover: one stop in log10 H

vec3 solarization_exposure_logh(vec3 log_h, vec2 px) {
    vec3 d = log_h - f.mod_solarization[0].z;
    vec3 q = clamp(d + SOLARIZATION_W, 0.0, 2.0 * SOLARIZATION_W);
    vec3 sp = mix(q * q / (4.0 * SOLARIZATION_W), d, greaterThanEqual(d, vec3(SOLARIZATION_W)));
    return log_h - 2.0 * f.mod_solarization[0].y * sp;
}
