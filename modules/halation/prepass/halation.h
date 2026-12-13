// Halation in the viewfinder (docs/08 §4, docs/12 M4): three small passes before the main pass. The prepass lives in
// the module folder modules/halation/prepass/ (Plan 5b), its shaders halation_src.frag and halation_blur.frag next to
// it. halation_src: red-layer exposure downscaled (factor 1, 2 or 4 depending on the radius) → halation_blur
// horizontal (two σ) → halation_blur vertical, mixed. Prepass of the module modules/halation (prepass, scope global):
// it binds the result as the module texture halation_halo, the hook exposure.logh adds it to the exposure.
// Deviation from 08 §4: the halo comes from the current frame, not from N−1, because halation_src reads the camera
// image directly at low resolution; a full intermediate image of the exposure is still not created.
#pragma once

#include <vulkan/vulkan.h>

#include <algorithm>
#include <map>
#include <string>

#include "film/film_pass.h"
#include "film/module.h"
#include "film/prepass.h"
#include "vk/resources.h"

namespace nlg::preview {

// Film without anti-halation layer: share per layer and radius in µm (README)
constexpr float kBareShare = 0.25f, kBareRadiusUm = 230.0f;

// Share 0 … 1 by which the film lacks an anti-halation layer: black-and-white infrared film (modules/infrared, kind 1).
// Share and radius of the halation then move towards kBareShare and kBareRadiusUm; 0 = halation of the film.
inline float halation_base_glow(const FilmSettings& s) {
    return std::clamp(s.infrared_amount, kMin_infrared_amount, kMax_infrared_amount) *
           std::clamp(s.infrared_kind, kMin_infrared_kind, kMax_infrared_kind) *
           std::clamp(s.infrared_glow, kMin_infrared_glow, kMax_infrared_glow);
}

class Halation : public Prepass {
public:
    Halation(const vk::Context& ctx, FilmPass& film) : ctx_(ctx), film_(film) {}
    ~Halation() override;
    Halation(const Halation&) = delete;
    Halation& operator=(const Halation&) = delete;

    const char* module_id() const override { return "halation"; }
    // Once for the whole image, also when computing in strips
    PrepassScope scope() const override { return PrepassScope::Global; }
    // Does the film have halation and is the control above 0, or does it lack an anti-halation layer
    // (halation_base_glow)? (Otherwise everything stays off and costs nothing.)
    bool enabled(const FilmSettings& s) const override;
    // Viewfinder (docs/32 §4.5): half the edge length compared with the photo, 2 × 2 exposures per small pixel, redone
    // only every second frame (in between the old halo image stays). The photo never calls this.
    void set_viewfinder(bool on) override { viewfinder_ = on; }
    // Create intermediate images for the output size (only on change) and bind them to the film pass.
    bool prepare(uint32_t width, uint32_t height, float um_per_px, std::string& error) override;
    // Record passes (before the main pass). set0: input image of the caller; push: uv mapping.
    bool record(VkCommandBuffer cmd, VkDescriptorSetLayout set0_layout, VkDescriptorSet set0, const float push[8],
                std::string& error) override;
    VkImageView output() const override { return out_.view; }
    // Create the pipeline for an input image with this set layout in advance (after prepare; viewfinder, docs/38 §13)
    bool warm(VkDescriptorSetLayout set0_layout, std::string& error) override;
    // Halo image stale (recorded but never submitted): definitely recompute in the next frame
    void invalidate() override { stale_ = true; }
    // Discard pipelines per set layout (the caller destroys its set layouts; a new one can have the same handle)
    void forget_pipelines() override;

private:
    // enabled() with the most recently set controls of the film
    bool on() const { return enabled(film_.last_settings()); }
    // Bind or release (placeholder) the output out_ as the module texture halation_halo, only on change
    void bind_texture();
    void release_texture();
    void destroy_targets();
    bool create_static(std::string& error);

    const vk::Context& ctx_;
    FilmPass& film_;
    bool static_ok_ = false;  // create_static complete
    uint32_t width_ = 0, height_ = 0, small_w_ = 0, small_h_ = 0, factor_ = 1;
    float sigma1_ = 0.0f, sigma2_ = 0.0f;
    bool viewfinder_ = false;
    bool stale_ = true;    // halo image empty or stale: definitely recompute in the next frame
    bool bound_ = false;   // out_ is bound as a module texture in the film pass
    uint32_t skip_ = 0;    // viewfinder: frames since the last recompute
    vk::Image src_, mid_, out_;
    VkFramebuffer fb_src_ = VK_NULL_HANDLE, fb_mid_ = VK_NULL_HANDLE, fb_out_ = VK_NULL_HANDLE;
    VkRenderPass rp_r_ = VK_NULL_HANDLE, rp_rg_ = VK_NULL_HANDLE;
    VkRenderPass rp_r_load_ = VK_NULL_HANDLE;  // from the second band of the source on, keeps the content (docs/38 §13)
    VkSampler sampler_ = VK_NULL_HANDLE;
    VkShaderModule vert_ = VK_NULL_HANDLE, src_frag_ = VK_NULL_HANDLE, blur_frag_ = VK_NULL_HANDLE;
    VkDescriptorSetLayout blur_set_layout_ = VK_NULL_HANDLE;
    VkDescriptorPool pool_ = VK_NULL_HANDLE;
    VkDescriptorSet set_blur1_ = VK_NULL_HANDLE, set_blur2_ = VK_NULL_HANDLE;
    VkPipelineLayout blur_layout_ = VK_NULL_HANDLE;
    VkPipeline blur1_ = VK_NULL_HANDLE, blur2_ = VK_NULL_HANDLE;
    struct SrcPipeline {
        VkPipelineLayout layout = VK_NULL_HANDLE;
        VkPipeline pipeline = VK_NULL_HANDLE;
    };
    std::map<VkDescriptorSetLayout, SrcPipeline> src_pipelines_;
    // Pipeline for the input image with this set layout (created on demand); nullptr on error
    SrcPipeline* src_pipeline(VkDescriptorSetLayout set0_layout, std::string& error);
};

}  // namespace nlg::preview
