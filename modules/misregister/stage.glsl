// Misregistration (docs/33 F2): red and blue shifted against green. In linear sRGB red (or blue) gets the difference
// between the scene at the shifted position and the scene at the image point; this preserves the light before it (light
// sources). Offset as a fraction of the long side, geometry from the position in the scene image (uv, center 0.5): the
// same in the viewfinder (rotated) and in the photo.
// mod_misregister[0] = (on, 0, 0, 0), mod_misregister[1] = (red x, y, blue x, y) as a fraction of the long side
vec3 misregister_scene_light(vec3 xyz, vec2 p, vec2 px) {
    vec2 asp = lens_aspect();
    vec3 rgb = XYZ_TO_SRGB_L * xyz;
    vec3 c0 = XYZ_TO_SRGB_L * scene_xyz(p);
    rgb.r += (XYZ_TO_SRGB_L * scene_xyz(p - f.mod_misregister[1].xy / asp)).r - c0.r;
    rgb.b += (XYZ_TO_SRGB_L * scene_xyz(p - f.mod_misregister[1].zw / asp)).b - c0.b;
    return SRGB_TO_XYZ_L * rgb;
}
