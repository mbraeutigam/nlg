// Light sources, bloom and viewfinder bokeh (docs/13 §3.1): scene light from the result of the prepass SceneOptics (texture
// scene_optics_light at output size) instead of scene_xyz(p). px = pixel center in the whole output image.
// mod_scene_optics[0] = (on = texture bound, prescale of the texture, 0, 0). The prescale (optics_prescale)
// keeps dark values in the strongly brightened viewfinder out of the subnormal range of fp16; here it is divided out again.
vec3 scene_optics_scene_source(vec2 p, vec2 px) {
    return texelFetch(scene_optics_light, ivec2(px), 0).rgb / f.mod_scene_optics[0].y;
}
