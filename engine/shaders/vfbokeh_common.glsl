// Bokeh in the viewfinder (docs/35 K6): shared values of the passes. Build rules as in the photo (docs/39 §14): depth layers,
// each layer convolved as a whole, composited from back to front; no light source detection.
// As in the photo: half lens via the circle of confusion per pixel (assignment to the layers), longitudinal chromatic aberration via a
// separate kernel per channel; therefore color and share are kept apart per channel (two targets).

layout(push_constant) uniform Params {
    vec4 row0;   // xyz like viewfinder.vert (output → camera buffer), w last layer (count − 1, upper limit of the position)
    vec4 row1;   // xyz like viewfinder.vert, w stripe diopter (docs/43): half width of the near band divided by the
                 // transition width (0 = image half)
    vec4 coc;    // x circle of confusion in output pixels per depth unit, y focus depth, z center of the first layer, w spacing
                 // of the layers (circle of confusion > 0 in front of, < 0 behind the focal plane)
    vec4 layer;  // x layer, y downscale factor (relative to the output), z sharp (1) or convolved (0), w edge length
                 // of the kernel cell
    vec4 lens;   // x kernel size of the layer (vfbokeh_conv), y first layer of a sum (1), z output pixels per pixel of the sums, w free
    // vfbokeh_norm: layer.x, y first and last sharp layer, z back sum present, w front sum present
    vec4 split;  // half lens (docs/42 §3.10): xy direction to the near image half divided by the transition width, z position of the
                 // dividing line divided by the transition width, w surcharge on the circle of confusion in the near half (0 = off)
} p;

// Location in the camera buffer for an output pixel (px: pixel center, size: output size)
vec2 buffer_uv(vec2 px, vec2 size) {
    vec2 st = px / size;
    return vec2(dot(p.row0.xyz, vec3(st, 1.0)), dot(p.row1.xyz, vec3(st, 1.0)));
}

// Position of a pixel (depth d, location px) among the layers: circle of confusion from the depth plus surcharge of the half lens
// (q across the screen: center 0, edge ±1), in layer spacings from the first layer. The surcharge depends on the location,
// so it is computed here per pixel instead of in the depth map.
// layer_weight: share of the layer p.layer.x, hard: 1 for the nearest layer, otherwise 0 (docs/39 §17.6).
float layer_pos(float d, vec2 px, vec2 size) {
    vec2 q = px / size * 2.0 - 1.0;
    float c = p.coc.x * (d - p.coc.y);
    if (p.split.w != 0.0) {  // half lens: only the focal plane switches between the image halves, soft transition
        float s = dot(p.split.xy, q) - p.split.z;
        if (p.row1.w > 0.0) s = p.row1.w - abs(s);  // stripe diopter: near is the band around the dividing line
        float t = clamp(0.5 + 0.5 * s, 0.0, 1.0);
        c += p.split.w * t * t * (3.0 - 2.0 * t);
    }
    return clamp((c - p.coc.z) / p.coc.w, 0.0, p.row0.w);
}

float layer_weight(float d, vec2 px, vec2 size) {
    return floor(layer_pos(d, px, size) + 0.5) == p.layer.x ? 1.0 : 0.0;
}

// Sum of the shares of the layers p.layer.x … p.layer.y (the sharp ones around the focal plane)
float sharp_weight(float d, vec2 px, vec2 size) {
    float n = floor(layer_pos(d, px, size) + 0.5);  // nearest layer, hard assignment
    return n >= p.layer.x && n <= p.layer.y ? 1.0 : 0.0;
}
