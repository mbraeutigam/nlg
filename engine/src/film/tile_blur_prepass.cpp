#include "film/tile_blur_prepass.h"

#include <android/log.h>

#include <cstring>

#include "adj_blur_frag.h"
#include "film/module.h"
#include "film/passes.h"
#include "viewfinder_vert.h"

namespace nlg::preview {

namespace {
constexpr VkFormat kFormat = VK_FORMAT_R16G16B16A16_SFLOAT;
}  // namespace

TileBlurPrepass::TileBlurPrepass(const vk::Context& ctx, FilmPass& film, const TileBlurConfig& config)
    : ctx_(ctx), film_(film), cfg_(config) {
    int n = 0;
    const ModuleInfo* mods = module_table(&n);
    for (int i = 0; i < n; ++i)
        if (std::strcmp(mods[i].id, cfg_.module_id) == 0) module_ = i;
    // Unknown module: configuration error (module_id without an entry in the registry); the prepass stays off
    if (module_ < 0)
        __android_log_print(ANDROID_LOG_ERROR, "nlg.film", "TileBlurPrepass: module %s is missing in the registry",
                            cfg_.module_id);
}

const ModuleBaked& TileBlurPrepass::baked() const {
    static const ModuleBaked kNone{};  // unknown module: not selected (tile_margin_px 0, never active)
    const PreviewTables& t = film_.tables();
    return module_ >= 0 && size_t(module_) < t.modules.size() ? t.modules[size_t(module_)] : kNone;
}

int TileBlurPrepass::tile_margin_px(const FilmSettings& s, float um_per_px) const {
    return cfg_.margin_px(s, baked(), um_per_px);
}

void TileBlurPrepass::bind_texture() {
    if (bound_ || !dens_.view) return;
    bound_ = film_.set_module_texture(cfg_.module_id, cfg_.texture, dens_.view,
                                      {1.0f, float(width_), float(height_), float(width_), float(height_)});
}

void TileBlurPrepass::release_texture() {
    if (!bound_) return;
    film_.set_module_texture(cfg_.module_id, cfg_.texture, VK_NULL_HANDLE, {});
    bound_ = false;
}

void TileBlurPrepass::after_prepare(float um_per_px, bool ok) {
    if (cfg_.after_prepare) cfg_.after_prepare(film_, film_.last_settings(), baked(), um_per_px, ok);
}

TileBlurPrepass::~TileBlurPrepass() {
    if (!ctx_.device || ctx_.hung) return;  // hung: the GPU may still use the objects, leak (vk::Context::hung)
    destroy_targets();
    VkDevice d = ctx_.device;
    for (auto& [l, sp] : src_pipelines_) {
        vkDestroyPipeline(d, sp.pipeline, nullptr);
        vkDestroyPipelineLayout(d, sp.layout, nullptr);
    }
    if (blur_) vkDestroyPipeline(d, blur_, nullptr);
    if (blur_layout_) vkDestroyPipelineLayout(d, blur_layout_, nullptr);
    if (pool_) vkDestroyDescriptorPool(d, pool_, nullptr);
    if (blur_set_layout_) vkDestroyDescriptorSetLayout(d, blur_set_layout_, nullptr);
    if (sampler_) vkDestroySampler(d, sampler_, nullptr);
    if (rp_) vkDestroyRenderPass(d, rp_, nullptr);
    if (vert_) vkDestroyShaderModule(d, vert_, nullptr);
    if (src_frag_) vkDestroyShaderModule(d, src_frag_, nullptr);
    if (blur_frag_) vkDestroyShaderModule(d, blur_frag_, nullptr);
}

void TileBlurPrepass::destroy_targets() {
    // Release first so no freed view stays in the set of the film pass (like Halation::destroy_targets;
    // FilmExtras and thus this prepass never outlives its FilmPass)
    release_texture();
    VkDevice d = ctx_.device;
    for (VkFramebuffer* fb : {&fb_dens_, &fb_tmp_}) {
        if (*fb) vkDestroyFramebuffer(d, *fb, nullptr);
        *fb = VK_NULL_HANDLE;
    }
    vk::destroy_image(ctx_, dens_);
    vk::destroy_image(ctx_, tmp_);
}

bool TileBlurPrepass::create_static(std::string& error) {
    if (static_ok_) return true;
    // On an error what was created stays; the next call creates only what is missing
    if (!(vert_ || make_module(ctx_, shader_viewfinder_vert, shader_viewfinder_vert_size, vert_, error)) ||
        !(src_frag_ || make_module(ctx_, cfg_.src_spv, cfg_.src_spv_size, src_frag_, error)) ||
        !(blur_frag_ || make_module(ctx_, shader_adj_blur_frag, shader_adj_blur_frag_size, blur_frag_, error)) ||
        !(rp_ || make_color_pass(ctx_, kFormat, rp_, error)))
        return false;
    VkSamplerCreateInfo sci{VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO};
    sci.magFilter = sci.minFilter = VK_FILTER_NEAREST;
    sci.addressModeU = sci.addressModeV = sci.addressModeW = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
    if (!sampler_ && vkCreateSampler(ctx_.device, &sci, nullptr, &sampler_) != VK_SUCCESS)
        return error = "tile blur sampler", false;
    VkDescriptorSetLayoutBinding b{0, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK_SHADER_STAGE_FRAGMENT_BIT, nullptr};
    VkDescriptorSetLayoutCreateInfo dslci{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO};
    dslci.bindingCount = 1;
    dslci.pBindings = &b;
    if (!blur_set_layout_ && vkCreateDescriptorSetLayout(ctx_.device, &dslci, nullptr, &blur_set_layout_) != VK_SUCCESS)
        return error = "tile blur set layout", false;
    VkDescriptorPoolSize ps{VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 2};
    VkDescriptorPoolCreateInfo dpci{VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO};
    dpci.maxSets = 2;
    dpci.poolSizeCount = 1;
    dpci.pPoolSizes = &ps;
    if (!pool_) {
        if (vkCreateDescriptorPool(ctx_.device, &dpci, nullptr, &pool_) != VK_SUCCESS) return error = "tile blur pool", false;
        VkDescriptorSetLayout layouts[2] = {blur_set_layout_, blur_set_layout_};
        VkDescriptorSet sets[2];
        VkDescriptorSetAllocateInfo dsai{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO};
        dsai.descriptorPool = pool_;
        dsai.descriptorSetCount = 2;
        dsai.pSetLayouts = layouts;
        if (vkAllocateDescriptorSets(ctx_.device, &dsai, sets) != VK_SUCCESS) {
            vkDestroyDescriptorPool(ctx_.device, pool_, nullptr);
            pool_ = VK_NULL_HANDLE;
            return error = "tile blur sets", false;
        }
        set_h_ = sets[0];
        set_v_ = sets[1];
    }
    VkPushConstantRange pcr{VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 0, 32};
    VkPipelineLayoutCreateInfo plci{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};
    plci.setLayoutCount = 1;
    plci.pSetLayouts = &blur_set_layout_;
    plci.pushConstantRangeCount = 1;
    plci.pPushConstantRanges = &pcr;
    if (!blur_layout_ && vkCreatePipelineLayout(ctx_.device, &plci, nullptr, &blur_layout_) != VK_SUCCESS)
        return error = "tile blur layout", false;
    static_ok_ = blur_ || make_fullscreen_pipeline(ctx_, vert_, blur_frag_, rp_, blur_layout_, blur_, error);
    return static_ok_;
}

bool TileBlurPrepass::prepare(uint32_t width, uint32_t height, float um_per_px, std::string& error) {
    active_ = cfg_.active(film_.last_settings(), baked(), um_per_px, sigma_);
    after_prepare(um_per_px, true);
    if (!active_) {
        release_texture();  // targets stay; the film skips the module (only one descriptor write on change)
        return true;
    }
    if (!create_static(error)) return false;
    if (width != width_ || height != height_ || !dens_.image) {
        destroy_targets();
        width_ = width;
        height_ = height;
        const VkImageUsageFlags usage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
        // Two images (12 M3, memory): density → horizontal into tmp_ → vertical back into dens_ (result)
        // Error: everything gone again and off, otherwise the next call would consider dens_ without framebuffer finished
        auto fail = [&] {
            destroy_targets();
            active_ = false;
            after_prepare(um_per_px, false);
            return false;
        };
        if (!vk::create_image(ctx_, vk::ImageKind::Tex2D, kFormat, width, height, 1, usage, dens_, error) ||
            !vk::create_image(ctx_, vk::ImageKind::Tex2D, kFormat, width, height, 1, usage, tmp_, error))
            return fail();
        if (!make_framebuffer(ctx_, rp_, dens_.view, width, height, fb_dens_) ||
            !make_framebuffer(ctx_, rp_, tmp_.view, width, height, fb_tmp_)) {
            error = "tile blur framebuffer";
            return fail();
        }
        VkDescriptorImageInfo ih{sampler_, dens_.view, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
        VkDescriptorImageInfo iv{sampler_, tmp_.view, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
        VkWriteDescriptorSet w[2]{};
        for (int k = 0; k < 2; ++k) {
            w[k] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET};
            w[k].dstSet = k == 0 ? set_h_ : set_v_;
            w[k].descriptorCount = 1;
            w[k].descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
            w[k].pImageInfo = k == 0 ? &ih : &iv;
        }
        vkUpdateDescriptorSets(ctx_.device, 2, w, 0, nullptr);
    }
    bind_texture();
    return true;
}

TileBlurPrepass::SrcPipeline* TileBlurPrepass::src_pipeline(VkDescriptorSetLayout set0_layout, std::string& error) {
    SrcPipeline& sp = src_pipelines_[set0_layout];
    if (!sp.pipeline) {
        VkDescriptorSetLayout layouts[2] = {set0_layout, film_.set_layout()};
        VkPushConstantRange pcr{VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 0, 32};
        VkPipelineLayoutCreateInfo plci{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};
        plci.setLayoutCount = 2;
        plci.pSetLayouts = layouts;
        plci.pushConstantRangeCount = 1;
        plci.pPushConstantRanges = &pcr;
        if (!sp.layout && vkCreatePipelineLayout(ctx_.device, &plci, nullptr, &sp.layout) != VK_SUCCESS)
            return error = "tile blur src layout", nullptr;
        if (!make_fullscreen_pipeline(ctx_, vert_, src_frag_, rp_, sp.layout, sp.pipeline, error)) return nullptr;
    }
    return &sp;
}

void TileBlurPrepass::forget_pipelines() {
    for (auto& [l, sp] : src_pipelines_) {
        if (sp.pipeline) vkDestroyPipeline(ctx_.device, sp.pipeline, nullptr);
        if (sp.layout) vkDestroyPipelineLayout(ctx_.device, sp.layout, nullptr);
    }
    src_pipelines_.clear();
}

bool TileBlurPrepass::warm(VkDescriptorSetLayout set0_layout, std::string& error) {
    return !active_ || src_pipeline(set0_layout, error) != nullptr;
}

bool TileBlurPrepass::record(VkCommandBuffer cmd, VkDescriptorSetLayout set0_layout, VkDescriptorSet set0,
                             const float push[8], std::string& error) {
    if (!active_) return true;
    SrcPipeline* spp = src_pipeline(set0_layout, error);
    if (!spp) return false;
    SrcPipeline& sp = *spp;
    const VkShaderStageFlags stages = VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT;
    begin_pass(cmd, rp_, fb_dens_, width_, height_);
    vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, sp.pipeline);
    VkDescriptorSet sets[2] = {set0, film_.set()};
    vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, sp.layout, 0, 2, sets, 0, nullptr);
    vkCmdPushConstants(cmd, sp.layout, stages, 0, 32, push);
    vkCmdDraw(cmd, 3, 1, 0, 0);
    vkCmdEndRenderPass(cmd);
    const float ph[8] = {1, 0, sigma_[0], sigma_[1], sigma_[2], 0, 0, 0};
    const float pv[8] = {0, 1, sigma_[0], sigma_[1], sigma_[2], 0, 0, 0};
    for (int pass = 0; pass < 2; ++pass) {
        begin_pass(cmd, rp_, pass == 0 ? fb_tmp_ : fb_dens_, width_, height_);
        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, blur_);
        vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, blur_layout_, 0, 1, pass == 0 ? &set_h_ : &set_v_,
                                0, nullptr);
        vkCmdPushConstants(cmd, blur_layout_, stages, 0, 32, pass == 0 ? ph : pv);
        vkCmdDraw(cmd, 3, 1, 0, 0);
        vkCmdEndRenderPass(cmd);
    }
    return true;
}

}  // namespace nlg::preview
