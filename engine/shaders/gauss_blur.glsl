// Gaussian in one direction for one channel, kernel like scipy.ndimage.gaussian_filter: radius ⌊4σ + 0.5⌋, edge repeated;
// σ < 0.15 without blurring. Shared by halation_blur and adj_blur.
float gauss_blur(sampler2D src, ivec2 d, int channel, float sigma) {
    ivec2 c = ivec2(gl_FragCoord.xy);
    if (sigma < 0.15) return texelFetch(src, c, 0)[channel];
    ivec2 size = textureSize(src, 0);
    int radius = int(4.0 * sigma + 0.5);
    float sum = 0.0, wsum = 0.0;
    for (int k = -radius; k <= radius; ++k) {
        float w = exp(-0.5 * float(k * k) / (sigma * sigma));
        sum += w * texelFetch(src, clamp(c + d * k, ivec2(0), size - 1), 0)[channel];
        wsum += w;
    }
    return sum / wsum;
}
