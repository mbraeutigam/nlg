// Shared prepass for blur per strip (Plan 5b, task 4): a source shader computes an intermediate image at
// strip size, adj_blur blurs it per layer (horizontal, vertical), the prepass binds the result as a
// module texture. The class knows no module: module ID, texture, source shader, σ, margin and inputs to the module come
// from TileBlurConfig, which each using module defines in modules/<id>/prepass/<id>.cpp (today adjacency,
// sabattier_film and sabattier_paper; module.yaml prepass: TileBlurPrepass, scope: tile). The order of the modules
// (film Mackie → adjacency effects → paper Mackie) follows from their reads.
#pragma once

#include <vulkan/vulkan.h>

#include <algorithm>
#include <array>
#include <cmath>
#include <cstddef>
#include <map>
#include <string>

#include "film/film_pass.h"
#include "film/prepass.h"
#include "film/tables.h"
#include "vk/resources.h"

namespace nlg::preview {

// Configuration of a module for TileBlurPrepass. The fields are the differences of the former kinds
// Adjacency::Kind { Adjacency, MackieFilm, MackiePaper }.
struct TileBlurConfig {
    const char* module_id;  // module (module.yaml id): baked values, module texture, set_module_texture/-inputs
    const char* texture;    // name of the module texture (module.yaml textures, source: prepass)
    const unsigned char* src_spv;  // source shader from the module folder (chain up to the site), header file <name>_frag.h
    size_t src_spv_size;
    // Does the prepass run, and with which σ per layer (pixels)? From controls s, baked values of the module b and pixel size.
    // If false, sigma_px has no meaning (record draws nothing).
    bool (*active)(const FilmSettings& s, const ModuleBaked& b, float um_per_px, std::array<float, 3>& sigma_px);
    // Required margin of a strip in pixels, without reserve: upper bound only from the baked values (prepass contract)
    int (*margin_px)(const FilmSettings& s, const ModuleBaked& b, float um_per_px);
    // Values to the module as soon as prepare has decided on/off (inputs via FilmPass::set_module_inputs);
    // nullptr: none. ok = false after an error when creating the targets (then off). Today only adjacency: strength per
    // layer.
    void (*after_prepare)(FilmPass& film, const FilmSettings& s, const ModuleBaked& b, float um_per_px, bool ok);
};

// Margin for TileBlurConfig::margin_px: ceil(radius_px) for radius_px > 0, otherwise 0; clamped to 1e6 before conversion
// to int (protects against overflow with a tiny um_per_px)
inline int tile_blur_margin(float radius_px) {
    return radius_px > 0.0f ? int(std::ceil(std::min(radius_px, 1.0e6f))) : 0;
}

class TileBlurPrepass : public Prepass {
public:
    // config must live as long as the prepass (the modules hold it statically)
    TileBlurPrepass(const vk::Context& ctx, FilmPass& film, const TileBlurConfig& config);
    ~TileBlurPrepass() override;
    TileBlurPrepass(const TileBlurPrepass&) = delete;
    TileBlurPrepass& operator=(const TileBlurPrepass&) = delete;

    // config.module_id
    const char* module_id() const override { return cfg_.module_id; }
    // Per strip (blur at strip size, margin via tile_margin_px)
    PrepassScope scope() const override { return PrepassScope::Tile; }
    // State after prepare (tables, controls, σ), not the controls passed in
    bool enabled(const FilmSettings&) const override { return active_; }
    // config.margin_px with the baked values of the module; only from the tables
    int tile_margin_px(const FilmSettings& s, float um_per_px) const override;
    bool prepare(uint32_t width, uint32_t height, float um_per_px, std::string& error) override;
    bool record(VkCommandBuffer cmd, VkDescriptorSetLayout set0_layout, VkDescriptorSet set0, const float push[8],
                std::string& error) override;
    VkImageView output() const override { return bound_ ? dens_.view : VK_NULL_HANDLE; }
    // Create the pipeline for an input image with this set layout in advance (after prepare), so that record builds none
    // in the frame (viewfinder, docs/38 §13)
    bool warm(VkDescriptorSetLayout set0_layout, std::string& error) override;
    // Discard pipelines per set layout (the caller destroys its set layouts; a new one may have the same handle)
    void forget_pipelines() override;

private:
    // Bind or release the result dens_ as a module texture (placeholder), only on change: flag bound_ of this instance,
    // no comparison of handles
    void bind_texture();
    void release_texture();
    // Baked values of the module (tables().modules[module_])
    const ModuleBaked& baked() const;
    // config.after_prepare, if set
    void after_prepare(float um_per_px, bool ok);
    void destroy_targets();
    bool create_static(std::string& error);

    const vk::Context& ctx_;
    FilmPass& film_;
    const TileBlurConfig& cfg_;
    int module_ = -1;  // Index kModule_<id> from module_table (constructor)
    bool static_ok_ = false;  // create_static complete
    bool active_ = false;
    bool bound_ = false;  // dens_ is bound as a module texture in the film pass
    uint32_t width_ = 0, height_ = 0;
    std::array<float, 3> sigma_{};
    vk::Image dens_, tmp_;  // dens_: first density, after the vertical pass the blurred density
    VkFramebuffer fb_dens_ = VK_NULL_HANDLE, fb_tmp_ = VK_NULL_HANDLE;
    VkRenderPass rp_ = VK_NULL_HANDLE;
    VkSampler sampler_ = VK_NULL_HANDLE;
    VkShaderModule vert_ = VK_NULL_HANDLE, src_frag_ = VK_NULL_HANDLE, blur_frag_ = VK_NULL_HANDLE;
    VkDescriptorSetLayout blur_set_layout_ = VK_NULL_HANDLE;
    VkDescriptorPool pool_ = VK_NULL_HANDLE;
    VkDescriptorSet set_h_ = VK_NULL_HANDLE, set_v_ = VK_NULL_HANDLE;
    VkPipelineLayout blur_layout_ = VK_NULL_HANDLE;
    VkPipeline blur_ = VK_NULL_HANDLE;
    struct SrcPipeline {
        VkPipelineLayout layout = VK_NULL_HANDLE;
        VkPipeline pipeline = VK_NULL_HANDLE;
    };
    std::map<VkDescriptorSetLayout, SrcPipeline> src_pipelines_;
    // Pipeline for the input image with this set layout (created on demand); nullptr on error
    SrcPipeline* src_pipeline(VkDescriptorSetLayout set0_layout, std::string& error);
};

}  // namespace nlg::preview
