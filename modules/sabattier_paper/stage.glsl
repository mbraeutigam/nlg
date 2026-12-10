// Sabattier on black-and-white paper (docs/13 §6.4): flash through the already developed silver, exposure per emulsion with
// t00 and t5, density d₂ of the second image; Mackie lines d₂ ← d₂ · e^(−m · max(0, G ⊛ d₁τ − d₁τ)) from the texture
// sabattier_paper_mackie (prepass sabattier_paper_src → adj_blur, strip size). px = pixel center in the whole output image.
// mod_sabattier_paper[0] = (on = selected, p(τ), q(τ), Mackie strength m or 0 without texture),
// [1] = flash (4 exposures), [2] = (t00, t5, paper D-max, 0)

// First image at time τ: d₁τ = p · D; input of the Mackie lines (sabattier_paper_src)
float sabattier_paper_first(float d) { return f.mod_sabattier_paper[0].y * d; }

float sabattier_paper_print_paper(float d, vec2 px) {
    float sdm = f.mod_sabattier_paper[2].z;
    float d1t = f.mod_sabattier_paper[0].y * d;
    vec4 sx = pow(10.0, -d1t) * max(1.0 - d1t / sdm, 0.0) * f.mod_sabattier_paper[1];
    float s_hard = sx.x * f.mod_sabattier_paper[2].x + sx.z * f.mod_sabattier_paper[2].y;
    float s_soft = sx.y * f.mod_sabattier_paper[2].x + sx.w * f.mod_sabattier_paper[2].y;
    float e_h = sdm / (1.0 + pow(max(s_hard, 1e-12), -f.paper.z));
    float e_s = sdm / (1.0 + pow(max(s_soft, 1e-12), -f.paper.w));
    float d2 = f.mod_sabattier_paper[0].z * sdm * (1.0 - exp(-(e_h + e_s) / sdm));
    float m = f.mod_sabattier_paper[0].w;
    if (m > 0.0 && !grey_reference) d2 *= exp(-m * max(0.0, texelFetch(sabattier_paper_mackie, ivec2(px - f.tile.xy), 0).r - d1t));
    return min(d + d2, sdm);
}
