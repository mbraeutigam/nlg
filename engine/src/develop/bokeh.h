// Bokeh from the depth map in the photo (docs/03 §4, docs/35 K6), mirror image of lab/nlglab/plugins/optics_bokeh.py.
// Construction rules from the patent review (docs/39 §14): depth layers, each convolved as a whole and composited from
// back to front; blur circle directly from aperture, focal length and focus (no reference aperture);
// shape fixed from the lens (circle or blade polygon, radial profile) and the same everywhere in the image; no
// light-source detection.
// Lenses of wave 3 (docs/42): one pupil for the whole image. Added are only a different pupil shape that is the same
// everywhere (mask, squeeze, blade curvature), a different radial profile (apodization, onion rings), a separate
// kernel per color channel (color-split aperture) and the half lens, which only shifts the focal plane per image position.
// Stars and rings arise from the pupil alone, not from amplifying bright pixels.
// Lenses of wave 4 (docs/43): the same kinds. New are sawtooth blades, the width of the bright edge, a
// bright core, discs brighter on one side, spherochromatism (radial profile per color channel), the strip diopter (band
// instead of image half) and further fixed masks. No subject templates.
#pragma once

#include <string>
#include <vector>

namespace nlg::vk {
struct Context;
}

namespace nlg::develop {

// Largest kernel radius; larger blur circles are computed on a reduced grid (like the lab). Lenses with
// fine pupil mask (onion rings, sieve, mesh) require up to kBokehMaxKernelPxFine via max_kernel_px.
inline constexpr int kBokehMaxKernelPx = 8;
inline constexpr int kBokehMaxKernelPxFine = 16;

// Fixed pupil mask from the preset, the same everywhere in the image (docs/42 §6.2); order as MASKS in the lab.
//   Annulus  ring: central obstruction with radius mask_a (mirror lens)
//   Sieve    sieve aperture: central opening and ring of mask_a holes, light share of the ring mask_b
//   Twin     two holes with radius mask_a at distance ±mask_b from the axis
//   Slit     slit of half width mask_a
//   Crescent crescent: circle without the circle of radius mask_b offset by mask_a
//   Chroma   color-split: channel 0 sees one half, the other channels the other
//   Mesh     mesh: mask_a cells across the diameter, bar width mask_b (share of the cell)
// Wave 4 (docs/43 §6):
//   Spider      mirror with struts: central obstruction mask_a, mask_b radial struts of width mask_c
//   Trichroma   three holes (radius mask_a, distance mask_b from the axis, offset by 120°), one per color channel
//   ChromaRings color zones: blue inside (up to mask_a), green in between, red outside (from mask_b); mask_c = overlap
//   Spiral      spiral arms: mask_a turns from the center to the edge, open share mask_b, mask_c arms
//   Checker     checkerboard: mask_a squares across the diameter
//   Rings       concentric rings: mask_a rings, open share mask_b, phase mask_c
//   Spokes      mask_b crossed slits of half width mask_a (2 = cross)
//   Phyllo      mask_a dots with radius mask_b in sunflower arrangement (golden angle)
//   Stripes     mask_a stripes across the diameter, open share mask_b, waves of height mask_c
//   Carpet      Sierpinski carpet of depth mask_a in the square of half edge length mask_b; the holes are open
enum class BokehMask { Disc, Annulus, Sieve, Twin, Slit, Crescent, Chroma, Mesh,
                       Spider, Trichroma, ChromaRings, Spiral, Checker, Rings, Spokes, Phyllo, Stripes, Carpet };
inline constexpr int kBokehMaskCount = 18;

struct BokehOptions {
    bool on = false;
    std::string depth_path;            // depth map (DepthMap, docs/37): upright, over the output crop
    float focus_x = 0.5f, focus_y = 0.5f;  // focus point in fractions of the whole upright image
    float f_number = 2.0f, focal_mm = 50.0f, near_m = 1.5f;
    int blades = 0;                    // 0 = round
    float roundness = 0.0f, rotation_deg = 0.0f;
    float ring = 0.0f, soft = 0.0f;    // bright edge, soft Gaussian share
    float spherical = 0.0f;            // > 0 overcorrected (edge behind), < 0 undercorrected (edge in front)
    float lca_um = 0.0f;               // longitudinal CA: image-side focus position red minus green (blue opposite)
    float blade_curvature = 0.0f;      // < 0: blade edges curved inward (star), corners stay
    float squeeze = 1.0f;              // squeeze of the pupil: vertically oval discs (anamorphic)
    float apodization = 0.0f;          // width σ of the bell T(ρ) = exp(−ρ²/2σ²) in pupil radii; 0 = off
    float onion_amount = 0.0f, onion_rings = 8.0f;  // onion rings: profile times 1 + strength · cos(2π · rings · ρ²)
    BokehMask mask = BokehMask::Disc;
    float mask_a = 0.0f, mask_b = 0.0f, mask_angle_deg = 0.0f;
    float mask_c = 0.0f;               // third number of the mask
    // Welle 4 (docs/43)
    float blade_skew = 0.0f;           // sawtooth: the radius falls by this share per blade (circular saw blade)
    float ring_power = 6.0f;           // width of the bright edge: profile ρ^ring_power, large = thin ring
    float core_amount = 0.0f;          // bright core of the disc (blur with halo)
    float skew = 0.0f, skew_angle_deg = 0.0f;  // disc brighter on one side and direction to the brighter side
    float spherical_chroma = 0.0f;     // spherochromatism: offset to spherical for red (blue opposite)
    float split_band = 0.0f;           // strip diopter: half width of the near band around the dividing line; 0 = image half
    // Half lens (split diopter): in the near image half the focus is closer by split_diopter. The direction to the
    // near half (0° right, 90° down, 180° left) and the position of the dividing line (0 center, ±1 edge) apply in the
    // upright image; split_width is the half width of the soft transition. 0 dpt = off.
    float split_diopter = 0.0f, split_angle_deg = 180.0f, split_pos = 0.0f, split_width = 0.15f;
    int max_kernel_px = kBokehMaxKernelPx;
    int orientation = 1;               // EXIF orientation of the image the kernel lies in; apply_bokeh sets it (shape upright)
    int layers = 16;
    double aspect = 0.0, zoom = 1.0;   // crop the depth map covers (like the output)

    bool operator==(const BokehOptions&) const = default;  // all fields; new fields count automatically
};

// Name of the mask in the adjustment JSON ("disc", "annulus" … as in the lab) → BokehMask; false for an unknown name.
bool bokeh_mask_from_name(const std::string& name, BokehMask& out);

// Reads {"bokeh": {…}} from the adjustment JSON of the app; if the entry is missing, on stays false.
bool parse_bokeh(const std::string& adjust_json, BokehOptions& out, std::string& error);

// Only the lens values from a JSON object {"blades": …, "mask": …} (the same names as in the entry "bokeh"),
// without depth map; for the core image in the lens selection of the app.
bool parse_bokeh_lens(const std::string& lens_json, BokehOptions& out, std::string& error);

// Read the depth map "NLGD" (Float16, 1 = near).
bool read_depth_map(const std::string& path, int& width, int& height, std::vector<float>& values, std::string& error);

// Depth per scene pixel: the map lies upright over the crop (aspect, zoom); the scene in the sensor's orientation
// (EXIF orientation). Outside the crop the nearest edge applies. Also delivers the focus depth (median in the
// window around the focus point, on the map).
void depth_for_scene(const std::vector<float>& map, int map_w, int map_h, int scene_w, int scene_h, int orientation,
                     const BokehOptions& o, std::vector<float>& depth, float& focus_depth);

// Bokeh on the scene light (H × W × 3, linear). um_per_px: pixel size on the film as in the film pass.
// ctx: with Vulkan context on the GPU (bokeh_gpu.cpp), on an error there or without a context on the CPU.
// used_gpu (optional): true if the GPU path computed the result.
bool apply_bokeh(std::vector<float>& xyz, int width, int height, int orientation, float um_per_px,
                 const BokehOptions& o, std::string& error, const vk::Context* ctx = nullptr, bool* used_gpu = nullptr);

// Partial steps (for tests): signed blur circle in pixels (+ in front, − behind the focal plane) and the
// normalized kernel for a radius r (side of the focal plane via the sign of signed_r).
float signed_coc_px(float depth, float focus_depth, float focal_mm, float f_number, float near_m, float um_per_px,
                    float shift_um);
// channel: color channel (0 … 2), for masks and profiles that differ per channel (color-split aperture,
// spherochromatism). In front of the focal plane (signed_r > 0) the pupil mask appears point-mirrored. The shape is
// upright in the image: o.orientation rotates it into the orientation of the image being convolved. The kernel is the same
// everywhere in the image.
std::vector<float> bokeh_kernel(float signed_r, const BokehOptions& o, int& size, int channel = 1);

// Position (x, y) in the rotated image (EXIF orientation; x to the right, y downward, center 0) → position in the upright image.
void bokeh_upright(int orientation, float& x, float& y);

// Half lens: offset to the focus depth (units of relative depth) at the upright image position (u, v) in −1 … 1.
float bokeh_split_shift(const BokehOptions& o, float u, float v);

}  // namespace nlg::develop
