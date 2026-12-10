// Bokeh in the viewfinder (docs/35 K6) as an approximation of the photo: the same kernels (develop::bokeh_kernel) and the
// same blur circle, but few depth layers and computed at reduced size. Build rules as in the photo (docs/39 §14.2):
// depth layers, each convolved as a whole, composited from back to front; no test per pixel pair, no
// light-source detection; the shape is the same everywhere in the image.
// As in the photo: longitudinal CA (own kernel per channel, hence color and share per channel separate: two targets per
// pass) and half lens (offset to the blur circle per pixel).
// Layers: kSideLayers per side of the focal plane plus the focal plane itself; kernel radius in the reduced grid
// at most kMaxKernel. The numbers are a speed compromise (measurements in docs/35 §5.2).
// Flow per image:
//   vfbokeh_prep   scene light once to ¼ and the position in the layers (block center); all layers then read only
//                  this small image instead of each reading the full scene light (that was the bottleneck).
//   per blurred layer:
//   vfbokeh_layer  share of the layer from the position (¼)
//   vfbokeh_down   chain, each halved down to factor 4 · 2^k of the layer (depending on the blur circle)
//   vfbokeh_conv   convolution with the kernels per channel (two targets: color, share)
//   vfbokeh_comp   over per channel into one of two sums at ¼ (behind or in front of the focal plane), two
//                  intermediate images each in alternation (an image cannot be read and written at the same time)
//   vfbokeh_norm   fully resolved: back, above it the sharp plane from the scene light, above it front, divided by the share.
//                  geteilt.
// Input is the scene light at output size (scene_optics_src), output the target of the same size.
#pragma once

#include <vulkan/vulkan.h>

#include <cstdint>
#include <string>
#include <vector>

#include "vk/context.h"
#include "vk/resources.h"

namespace nlg::preview {

struct ViewBokehParams {
    bool on = false;
    std::vector<float> depth;          // depth, camera buffer orientation, rows from the top, 1 = near (like DepthMap); coarser than the image (518 px)
    int depth_w = 0, depth_h = 0;
    float focus_u = 0.5f, focus_v = 0.5f;  // focus point in the camera buffer (0 … 1)
    float f_number = 2.0f, focal_mm = 50.0f, near_m = 1.5f;
    int blades = 0;
    float roundness = 0.0f, ring = 0.0f, soft = 0.0f, spherical = 0.0f;
    float lca_um = 0.0f;               // longitudinal CA: image-side focus position red minus green (blue opposite)
    // Lenses of wave 3 (docs/42), meaning as in develop::BokehOptions: pupil shape, radial profile, half lens
    float blade_curvature = 0.0f, squeeze = 1.0f, apodization = 0.0f, onion_amount = 0.0f, onion_rings = 8.0f;
    int mask = 0;                      // develop::BokehMask as a number
    float mask_a = 0.0f, mask_b = 0.0f, mask_angle_deg = 0.0f;
    float split_diopter = 0.0f, split_angle_deg = 180.0f, split_pos = 0.0f, split_width = 0.15f;
    // Lenses of wave 4 (docs/43), meaning as in develop::BokehOptions
    float rotation_deg = 0.0f, blade_skew = 0.0f, ring_power = 6.0f, core_amount = 0.0f, skew = 0.0f, skew_angle_deg = 0.0f;
    float spherical_chroma = 0.0f, split_band = 0.0f, mask_c = 0.0f;
    int orientation = 1;               // EXIF orientation of the screen relative to the upright photo (phone held sideways: 6 or 8)
    uint32_t generation = 0;           // increases with every change
};

class ViewBokeh {
public:
    explicit ViewBokeh(const vk::Context& ctx) : ctx_(ctx) {}
    ~ViewBokeh();
    ViewBokeh(const ViewBokeh&) = delete;
    ViewBokeh& operator=(const ViewBokeh&) = delete;

    // Create layers, kernels and intermediate images for output size and values. scene: scene light, out: target (both at
    // output size, RGBA16F). On an error the viewfinder continues without bokeh (active() false, logged) until the values
    // or the size change; returns true then. active() says whether there is anything to compute. Runs every
    // image: if nothing changes, the call costs nothing; for a new prepass (different scene/out) only the references are
    // set again; for a new depth only that is written into the intermediate buffer (copy in record).
    bool prepare(uint32_t width, uint32_t height, float um_per_px, const ViewBokehParams& p, VkImageView scene,
                 VkImageView out, std::string& error);
    bool active() const { return active_; }
    // Scene light and target are destroyed (the prepass rebuilds them): forget references so the next prepare
    // binds them anew, even if a new handle has the same value.
    void forget_views() { scene_ = out_ = VK_NULL_HANDLE; }
    // push: uv mapping output → camera buffer (like viewfinder.vert).
    // All passes into the command buffer of the image (also the copy of a new depth, without waiting for the GPU).
    bool record(VkCommandBuffer cmd, const float push[8], std::string& error);
    // Call when the command buffer of the last record() was discarded without submit: the next record() copies the
    // staged kernels and depth again (VF-10, VF-08).
    void invalidate() {
        if (staged_) depth_dirty_ = true;
        if (kernels_staged_) kernels_dirty_ = true;
    }
    bool depth_pending() const { return depth_dirty_; }  // for tests: next record() copies a new depth

private:
    struct Target {
        vk::Image image;
        VkFramebuffer fb = VK_NULL_HANDLE;
    };
    // Two images (color · share per channel, share per channel; rgb = red, green, blue) with a shared framebuffer, so one
    // pass writes both
    struct Pair {
        vk::Image c, a;
        VkFramebuffer fb = VK_NULL_HANDLE;
    };
    struct Layer {
        float centre = 0.0f;  // blur circle of green in output pixels (+ in front, − behind the focal plane)
        bool sharp = true;    // without convolution at full resolution
        uint32_t factor = 1, w = 0, h = 0;   // factor 4 · 2^k and size of the convolved layer
        int ksize = 1;                       // largest kernel of the layer (all channels), centered in the cell
        std::vector<Target> chain;           // layer at ¼, then halved each time down to the factor
        std::vector<VkDescriptorSet> down_sets;  // halving: chain[j] → chain[j + 1]
        Pair conv;
        VkDescriptorSet layer_set = VK_NULL_HANDLE, conv_set = VK_NULL_HANDLE, comp_set = VK_NULL_HANDLE;
        Pair* sum = nullptr;  // target in the sum (back or front); the layers of a sum alternate between two images
        bool first = false;   // first layer of its sum
    };
    bool create_static(std::string& error);
    bool make_target(Target& t, uint32_t w, uint32_t h, std::string& error);
    bool make_pair(Pair& t, uint32_t w, uint32_t h, std::string& error);
    void destroy_target(Target& t);
    void destroy_pair(Pair& t);
    void destroy_dynamic();
    void destroy_layers();  // everything except the images that depend only on the output size (sums, prep target)
    bool prepare_impl(uint32_t width, uint32_t height, float um_per_px, const ViewBokehParams& p, VkImageView scene,
                      VkImageView out, std::string& error);
    // Set with six images (bindings 0 … 5); fill missing ones (nullptr) with a valid image (the kernels), because
    // every binding of the layout needs an image.
    VkDescriptorSet make_set(const VkImageView (&views)[6], std::string& error);
    // Reset references to scene light and target (framebuffer of the target, sets of vfbokeh_prep and vfbokeh_norm);
    // necessary when the prepass is rebaked without size or values changing.
    bool bind_views(VkImageView scene, VkImageView out, std::string& error);
    void draw(VkCommandBuffer cmd, VkRenderPass rp, VkFramebuffer fb, uint32_t w, uint32_t h, VkPipeline pipe,
              VkDescriptorSet set, const float push[24]);

    const vk::Context& ctx_;
    bool static_ok_ = false;  // create_static complete
    bool active_ = false;
    uint32_t width_ = 0, height_ = 0, generation_ = 0;  // output size; last adopted generation
    float um_ = 0.0f;
    bool built_ = false;
    bool failed_ = false;              // last build failed: no new attempt for the same generation and size
    uint32_t failed_generation_ = 0, failed_w_ = 0, failed_h_ = 0;
    VkImageView scene_ = VK_NULL_HANDLE, out_ = VK_NULL_HANDLE;
    // k_: blur circle in output pixels per depth unit; focus_: focus depth; first_: center of the first layer; step_: spacing
    float k_ = 0.0f, focus_ = 0.0f, first_ = 0.0f, step_ = 1.0f;
    float band_ = 0.0f;                // strip diopter: half width of the near band divided by the transition width; 0 = image half
    float split_[4] = {0, 0, 0, 0};    // half lens like p.split in vfbokeh_common.glsl; w = 0: off
    float reach_ = 0.0f;               // largest blur circle for which layers and kernels are created
    static constexpr int kLensValues = 31;
    float lens_[kLensValues] = {-1};   // values on which kernels and reach depend (order in prepare)
    int cell_ = 1;
    std::vector<Layer> layers_;
    vk::Image depth_, kernels_;
    vk::Buffer depth_staging_;         // new depth; copied in record() in the command buffer of the image (instead of upload_image, which waits for the GPU)
    bool depth_dirty_ = false;
    bool staged_ = false;              // depth_staging_ holds the newest depth for the current depth_
    vk::Buffer kernel_staging_;        // kernel atlas of the last rebuild; copied in record() like the depth (VF-08)
    bool kernels_dirty_ = false;
    bool kernels_staged_ = false;      // kernel_staging_ holds the atlas of the current kernels_
    Pair back_[2], front_[2];          // sums behind and in front of the focal plane (¼ resolution), alternating
    uint32_t sum_w_ = 0, sum_h_ = 0;
    int sharp0_ = 0, sharp1_ = 0;      // first and last sharp layer (without convolution, only in vfbokeh_norm)
    int back_n_ = 0, front_n_ = 0;     // layers per sum
    VkFramebuffer out_fb_ = VK_NULL_HANDLE;
    VkDescriptorSet norm_set_ = VK_NULL_HANDLE;
    VkRenderPass rp_ = VK_NULL_HANDLE, rp2_ = VK_NULL_HANDLE;
    VkSampler sampler_ = VK_NULL_HANDLE;
    VkShaderModule vert_ = VK_NULL_HANDLE, layer_frag_ = VK_NULL_HANDLE, conv_frag_ = VK_NULL_HANDLE,
                   comp_frag_ = VK_NULL_HANDLE, norm_frag_ = VK_NULL_HANDLE, down_frag_ = VK_NULL_HANDLE,
                   prep_frag_ = VK_NULL_HANDLE;
    VkDescriptorSetLayout set_layout_ = VK_NULL_HANDLE;
    VkDescriptorPool pool_ = VK_NULL_HANDLE;
    VkPipelineLayout layout_ = VK_NULL_HANDLE;
    VkPipeline layer_ = VK_NULL_HANDLE, conv_ = VK_NULL_HANDLE, comp_ = VK_NULL_HANDLE, norm_ = VK_NULL_HANDLE,
               down_ = VK_NULL_HANDLE, prep_ = VK_NULL_HANDLE;
    Target prep_target_;               // vfbokeh_prep: rgb scene light, a position in the layers, ¼ resolution
    VkDescriptorSet prep_set_ = VK_NULL_HANDLE;
};

}  // namespace nlg::preview
