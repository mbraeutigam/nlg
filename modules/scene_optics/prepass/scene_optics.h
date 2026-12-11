// Light sources in the viewfinder (docs/13 §3.1, §7): glow, diffusion and fog on the scene light, before table A.
// Per block L' = (1 − a) · L + a · Σ wₖ · G(σₖ) ⊛ L, several blocks one after another. Gaussian as in the lab
// (lab/nlglab/plugins/optics_film._blur): σ < 0.15 pixel without blur, up to 12 pixels at full resolution,
// above that downscaled by f = ⌊σ / 6⌋ (downscaling like ndimage.zoom, Gaussian σ / f, back to full size).
// Passes: scene_optics_src (scene light at output size) → per block a copy with (1 − a) and added
// blurs (adj_blur, scene_optics_scale). Prepass of the module modules/scene_optics (prepass, scope global): it binds the
// result as the module texture scene_optics_light, the hook scene.source reads it instead of scene_xyz.
//
// Code in the module folder (Plan 5b, task 3, formerly engine/src/film/optics.h): shaders scene_optics_src.frag and
// scene_optics_scale.frag next to it. The core includes this header only in FilmExtras::set_view_bokeh (bokeh is not
// a module).
#pragma once

#include <vulkan/vulkan.h>

#include <array>
#include <map>
#include <string>
#include <vector>

#include "film/film_pass.h"
#include "film/prepass.h"
#include "film/view_bokeh.h"
#include "vk/resources.h"

namespace nlg::preview {

// Prescaling of the texture scene_optics_light (modules/scene_optics/engine.cpp): camera image with brightening 2^EV,
// otherwise 1. scene_optics_src writes the light multiplied by it, the hook scene.source divides again when reading.
float optics_prescale(const FilmSettings& s);

class SceneOptics : public Prepass {
public:
    SceneOptics(const vk::Context& ctx, FilmPass& film) : ctx_(ctx), film_(film) {}
    ~SceneOptics() override;
    SceneOptics(const SceneOptics&) = delete;
    SceneOptics& operator=(const SceneOptics&) = delete;

    const char* module_id() const override { return "scene_optics"; }
    // Once for the whole image, also when computing in strips
    PrepassScope scope() const override { return PrepassScope::Global; }
    bool replaces_scene() const override { return true; }  // hook scene.source
    // Does record draw anything? (Only bokeh without visible blur: no, the film reads the scene light itself.) Depends
    // on the state after prepare (blocks of the film, bloom, HQ, bokeh), not on the controls passed in.
    bool enabled(const FilmSettings&) const override { return active_ && (bokeh_active_ || !ops_.empty()); }
    // Bokeh in the viewfinder before the blocks (slot OPTIK, docs/03 §2); p null = off. engine belongs to the
    // viewfinder (Viewfinder::view_bokeh_), not to the film, and survives film changes and rebaking (pipelines,
    // kernels, depth stay); the optics gets only the pointer. Both pointers must stay valid until the next call.
    void set_bokeh(const ViewBokehParams* p, ViewBokeh* engine) {
        bokeh_params_ = p;
        bokeh_ = engine;
    }
    // HQ preview off (docs/09 §4.1): skip light-source blocks and bloom; bokeh stays. Takes effect with the next
    // prepare.
    void set_hq(bool on) override { ops_on_ = on; }
    // Create intermediate images for the output size (only on change) and bind the result to the film pass
    bool prepare(uint32_t width, uint32_t height, float um_per_px, std::string& error) override;
    bool record(VkCommandBuffer cmd, VkDescriptorSetLayout set0_layout, VkDescriptorSet set0, const float push[8],
                std::string& error) override;
    // Bound result (s0 or s1); VK_NULL_HANDLE as long as the film reads the scene light itself
    VkImageView output() const override { return bound_view_; }
    // Create the pipeline for an input image with this set layout in advance (after prepare; viewfinder, docs/38 §13)
    bool warm(VkDescriptorSetLayout set0_layout, std::string& error) override;
    // Discard pipelines per set layout (the caller destroys its set layouts; a new one can have the same handle)
    void forget_pipelines() override;

private:
    struct Target {
        vk::Image image;
        VkFramebuffer fb = VK_NULL_HANDLE;
        VkDescriptorSet set = VK_NULL_HANDLE;
    };
    struct Comp {
        float sigma = 0.0f, gain = 0.0f;  // σ in pixels of the respective resolution, weight a · wₖ
        float weight = 0.0f;              // wₖ (bloom: gain follows the control without new targets)
        uint32_t factor = 1, w = 0, h = 0;
        bool small = false;  // via own targets a/b (downscaled or, for bloom, with mask at full size)
        Target a, b;  // downscaled: downscale into a, horizontal to b, vertical back to a
    };
    struct Op {
        float amount = 0.0f;
        float highlights = 0.0f;  // bloom: share k "highlights only" (0 = all light)
        std::array<float, 3> tint{1.0f, 1.0f, 1.0f};  // bloom: tint of the scattered light (linear sRGB, Y = 1)
        std::array<float, 4> neutral{0.0f, 1.0f, 0.0f, 0.0f};  // bloom: white of the scene light (XYZ, Y = 1), w share
        std::vector<Comp> comps;
        // All kernels downscaled and at most kSumLevels (bloom): one pass scene_optics_sum instead of copy and
        // additive upscales; sum[i] reads s0 (i = 0) or s1 (i = 1) as the block input (MOD-10)
        bool summed = false;
        VkDescriptorSet sum[2] = {VK_NULL_HANDLE, VK_NULL_HANDLE};
    };
    bool create_static(std::string& error);
    bool make_target(Target& t, uint32_t w, uint32_t h, std::string& error);
    bool make_sum_sets(Op& op, std::string& error);
    void destroy_target(Target& t);
    void destroy_targets();
    // Bind the result as the module texture scene_optics_light; VK_NULL_HANDLE releases it (placeholder, the film
    // reads the scene light itself). Calls FilmPass::set_module_texture only on change.
    void bind_output(VkImageView view);
    // label: name of the partial job in vk::JobStats (docs/38 §13); string literal
    void draw(VkCommandBuffer cmd, const char* label, VkRenderPass rp, const Target& dst, uint32_t w, uint32_t h,
              VkPipeline pipe, VkPipelineLayout layout, VkDescriptorSet src, const float push[8],
              const float* tint = nullptr, const float* neutral = nullptr);

    const vk::Context& ctx_;
    FilmPass& film_;
    bool static_ok_ = false;  // create_static complete
    bool active_ = false;
    const ViewBokehParams* bokeh_params_ = nullptr;
    ViewBokeh* bokeh_ = nullptr;
    bool bokeh_active_ = false;
    uint32_t width_ = 0, height_ = 0;
    float um_ = 0.0f;
    bool bloom_ = false;  // last block is the bloom (FilmSettings::bloom)
    bool ops_on_ = true;        // blocks compute (set_hq)
    bool built_ops_on_ = true;  // state of ops_on_ with which ops_ was created
    VkImageView bound_view_ = VK_NULL_HANDLE;  // bound in the film pass as scene_optics_light
    std::vector<Op> ops_;
    Target s0_, s1_, tmp_;
    VkRenderPass rp_ = VK_NULL_HANDLE, rp_load_ = VK_NULL_HANDLE;
    VkSampler sampler_ = VK_NULL_HANDLE;
    VkShaderModule vert_ = VK_NULL_HANDLE, src_frag_ = VK_NULL_HANDLE, scale_frag_ = VK_NULL_HANDLE,
                   blur_frag_ = VK_NULL_HANDLE, sum_frag_ = VK_NULL_HANDLE, scale_scene_frag_ = VK_NULL_HANDLE,
                   sum_scene_frag_ = VK_NULL_HANDLE;
    VkDescriptorSetLayout sum_set_layout_ = VK_NULL_HANDLE;  // block input + kSumLevels levels
    VkPipelineLayout sum_layout_ = VK_NULL_HANDLE;
    VkPipeline sum_ = VK_NULL_HANDLE;
    VkDescriptorSetLayout set_layout_ = VK_NULL_HANDLE;
    VkDescriptorPool pool_ = VK_NULL_HANDLE;
    VkPipelineLayout layout_ = VK_NULL_HANDLE;
    VkPipeline scale_ = VK_NULL_HANDLE, scale_add_ = VK_NULL_HANDLE, blur_ = VK_NULL_HANDLE, blur_add_ = VK_NULL_HANDLE;
    struct SrcPipeline {
        VkPipelineLayout layout = VK_NULL_HANDLE;
        VkPipeline pipeline = VK_NULL_HANDLE;
    };
    // Per set layout of the input image: scene_optics_src, or with direct_ the downscale and the sum that read the scene
    struct ScenePipelines {
        SrcPipeline src, down, sum;
    };
    std::map<VkDescriptorSetLayout, ScenePipelines> src_pipelines_;
    // Pipelines for the input image with this set layout (created on demand, those that direct_ needs); nullptr on error
    ScenePipelines* src_pipeline(VkDescriptorSetLayout set0_layout, std::string& error);
    void destroy_scene_pipelines();
    // One block whose kernels are all downscaled, without bokeh, not the camera image (photo with bloom only): its
    // downscale and sum passes read the scene light directly, s0 is not created (docs/49 MOD-02: one full-size fp16
    // image less)
    bool direct_ = false;
    bool direct_ops_ = false;  // the block list alone would allow direct_
};

}  // namespace nlg::preview
