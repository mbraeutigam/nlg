// Dye transfer: separations of the output (linear sRGB), density per record x = −log10 c (c ≥ 0.002). Matrices with the
// slope k around middle grey: x' = M + k · (x − M), M = 0.745 (Y 0.18). Masked separations: x'' = m + s · (x' − m), m =
// mean of the three records, s = saturation. Dye densities d = clamp(x'', 0, 3.2) of cyan, magenta, yellow; every dye
// also absorbs a little outside its band. Density per channel D = K_C · d.r + K_M · d.g + K_Y · d.b; the K of a channel
// sum to 1, so greys stay grey. Print = paper · 10^−D, mixed with amount.
// mod_dye_transfer[0] = (on, amount, k, s)
const float DYE_TRANSFER_MID = 0.745;
const float DYE_TRANSFER_DMAX = 3.2;
const vec3 DYE_TRANSFER_PAPER = vec3(0.93, 0.93, 0.91);
const vec3 DYE_TRANSFER_CYAN = vec3(0.94, 0.10, 0.04);
const vec3 DYE_TRANSFER_MAGENTA = vec3(0.05, 0.86, 0.12);
const vec3 DYE_TRANSFER_YELLOW = vec3(0.01, 0.04, 0.84);

vec3 dye_transfer_print_color(vec3 c, vec2 px) {
    vec4 h = f.mod_dye_transfer[0];
    vec3 x = -log2(max(c, vec3(0.002))) * 0.30102999566;
    x = DYE_TRANSFER_MID + h.z * (x - DYE_TRANSFER_MID);
    float m = (x.r + x.g + x.b) / 3.0;
    vec3 d = clamp(m + h.w * (x - m), 0.0, DYE_TRANSFER_DMAX);
    vec3 dens = d.r * DYE_TRANSFER_CYAN + d.g * DYE_TRANSFER_MAGENTA + d.b * DYE_TRANSFER_YELLOW;
    return mix(c, DYE_TRANSFER_PAPER * exp2(-3.32192809489 * dens), h.y);
}
