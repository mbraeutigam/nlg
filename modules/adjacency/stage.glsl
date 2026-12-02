// Adjacency effects (docs/02 §2.4): D' = D + a · (D − G ⊛ D) per layer, blurred density from the prepass
// (adjacency_src → adj_blur, texture adjacency_blurred in strip size). px = pixel center in the whole output image; the
// texture starts at the origin of the strip (f.tile.xy).
// mod_adjacency[0] = (an = texture bound ∧ strength > 0, a_r · s, a_g · s, a_b · s)
vec3 adjacency_negative_density(vec3 dens, vec3 log_h, vec2 px) {
    vec3 blurred = texelFetch(adjacency_blurred, ivec2(px - f.tile.xy), 0).rgb;
    return max(dens + f.mod_adjacency[0].yzw * (dens - blurred), 0.0);
}
