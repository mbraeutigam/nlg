// Film scanner (line CCD) on the output (linear sRGB). The sensor line lies across the long side of the frame, the
// film moves along it: the scan direction is the long side. The scanner samples at the output resolution.
// (a) Streaks: gain 1 + A · (½ · (2 r(i) − 1) + ½ · (2 n(a) − 1)), constant along the scan direction. r(i) = random
//     number of sensor cell i (pixel index across the scan direction), n = 1D value noise on a grid of 300 µm across
//     (bands of neighbouring cells). A = 0.04 · streaks · amount.
// (b) Read noise: constant σ_T = s in transmittance (linear), as a log-normal factor so that the output stays positive:
//     o · exp(σ z − σ²/2) per channel with σ = s / max(o, s), z standard normal (Box–Muller), mean of the factor 1.
//     s = 0.005 · shadow_noise · amount. Relative to the signal the noise grows where the image is dark (dense film).
// Frame: crop frame_w, frame_h centered in the output image (swapped in the rotated viewfinder); the long side follows
// from the half extents of the frame. Randomness: integer hash (lowbias32, Chris Wellons, hash-prospector, Unlicense),
// fixed streams, the same in the lab.
// mod_scanner[0] = (on, A, s, 0), [1] = (frame_w, frame_h, 0, 0)
const float SCANNER_BAND_UM = 300.0;

uint scanner_hash(uint x) {
    x ^= x >> 16;
    x *= 0x7feb352du;
    x ^= x >> 15;
    x *= 0x846ca68bu;
    x ^= x >> 16;
    return x;
}

float scanner_unit(uint h) {
    return (float(h >> 8) + 0.5) * (1.0 / 16777216.0);
}

// Random number of the cell i of the sensor line (stream s)
float scanner_rand(int i, uint s) {
    return scanner_unit(scanner_hash((uint(i) * 73856093u) ^ scanner_hash(s)));
}

// 1D value noise 0 … 1 with smooth interpolation between the grid points
float scanner_noise(float a, uint s) {
    float fl = floor(a);
    int i = int(fl);
    float t = a - fl;
    t = t * t * (3.0 - 2.0 * t);
    return mix(scanner_rand(i, s), scanner_rand(i + 1, s), t);
}

float scanner_next(inout uint st) {
    st = scanner_hash(st + 0x9e3779b9u);
    return scanner_unit(st);
}

vec3 scanner_aging_color(vec3 c, vec2 px) {
    vec2 fr = f.mod_scanner[1].xy;
    vec2 ts = lens_aspect();
    if ((ts.x >= ts.y) != (f.geo.x >= f.geo.y)) fr = fr.yx;
    vec2 hf = f.geo.xy * fr;  // frame extents (px)
    bool wide = hf.x >= hf.y;
    vec3 o = c;
    float amp = f.mod_scanner[0].y;
    if (amp > 0.0) {
        float across = wide ? px.y : px.x;
        float a = (across - 0.5 * (wide ? f.geo.y : f.geo.x)) * f.geo.z / SCANNER_BAND_UM;
        float cell = 2.0 * scanner_rand(int(floor(across)), 11u) - 1.0;
        float band = 2.0 * scanner_noise(a, 13u) - 1.0;
        o *= 1.0 + amp * (0.5 * cell + 0.5 * band);
    }
    float s = f.mod_scanner[0].z;
    if (s > 0.0) {
        ivec2 ip = ivec2(floor(px));
        uint st = scanner_hash((uint(ip.x) * 73856093u) ^ (uint(ip.y) * 19349663u) ^ scanner_hash(17u));
        float u1 = scanner_next(st), u2 = scanner_next(st), u3 = scanner_next(st), u4 = scanner_next(st);
        float r1 = sqrt(-2.0 * log(u1)), r2 = sqrt(-2.0 * log(u3));
        vec3 z = vec3(r1 * cos(6.2831853 * u2), r1 * sin(6.2831853 * u2), r2 * cos(6.2831853 * u4));
        vec3 sig = s / max(o, vec3(s));
        o *= exp(sig * z - 0.5 * sig * sig);
    }
    return o;
}
