// Multiple exposure (module folder modules/multi_exposure/prepass/): pass multi_exposure_src, interface see
// multi_exposure.h. bind_multi_exposure lives in modules/multi_exposure/engine.cpp.
#include "multi_exposure.h"

#include <algorithm>

#include "film/passes.h"
#include "multi_exposure_src_frag.h"
#include "sequence_fold_frag.h"
#include "viewfinder_vert.h"

namespace nlg::preview {

namespace {
constexpr VkFormat kFormat = VK_FORMAT_R16G16B16A16_SFLOAT;
constexpr VkShaderStageFlags kStages = VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT;
}  // namespace

MultiExposure::~MultiExposure() {
    if (!ctx_.device) return;
    VkDevice d = ctx_.device;
    destroy_pipelines();
    if (fb_) vkDestroyFramebuffer(d, fb_, nullptr);
    vk::destroy_image(ctx_, target_);
    for (VkRenderPass rp : {rp_, rp_load_})
        if (rp) vkDestroyRenderPass(d, rp, nullptr);
    destroy_pipe(fold_);
    if (empty_layout_) vkDestroyDescriptorSetLayout(d, empty_layout_, nullptr);
    for (VkShaderModule m : {vert_, frag_, fold_frag_})
        if (m) vkDestroyShaderModule(d, m, nullptr);
}

void MultiExposure::destroy_pipe(Pipe& p) {
    if (p.first) vkDestroyPipeline(ctx_.device, p.first, nullptr);
    if (p.add) vkDestroyPipeline(ctx_.device, p.add, nullptr);
    if (p.layout) vkDestroyPipelineLayout(ctx_.device, p.layout, nullptr);
    p = {};
}

void MultiExposure::destroy_pipelines() {
    for (auto& [l, p] : pipes_) destroy_pipe(p);
    pipes_.clear();
}

void MultiExposure::set_film(FilmPass& film) {
    film_ = &film;
    bound_film_ = nullptr;  // new film (may sit at the address of the old one): bind again
    bind();
}

void MultiExposure::bind() {
    const VkImageView view = count_ > 0 ? target_.view : VK_NULL_HANDLE;
    const bool rebind = view != VK_NULL_HANDLE &&
                        (bound_film_ != film_ || bound_view_ != view || bound_generation_ != generation_);
    bind_multi_exposure(*film_, view, count_, rebind);
    if (rebind) {
        bound_film_ = film_;
        bound_view_ = view;
        bound_generation_ = generation_;
    }
}

bool MultiExposure::create_static(std::string& error) {
    if (static_ok_) return true;
    static_ok_ = (vert_ || make_module(ctx_, shader_viewfinder_vert, shader_viewfinder_vert_size, vert_, error)) &&
                 (frag_ ||
                  make_module(ctx_, shader_multi_exposure_src_frag, shader_multi_exposure_src_frag_size, frag_, error)) &&
                 (rp_ || make_color_pass(ctx_, kFormat, rp_, error)) &&
                 (rp_load_ || make_color_pass(ctx_, kFormat, rp_load_, error, true));
    return static_ok_;
}

bool MultiExposure::prepare(uint32_t width, uint32_t height, std::string& error) {
    if (!create_static(error)) return false;
    if (width == width_ && height == height_ && target_.image) return true;
    // The old target stays until the new one holds its content (the viewfinder changes its size with the quality control)
    vk::Image old = target_;
    const VkFramebuffer old_fb = fb_;
    target_ = vk::Image{};
    fb_ = VK_NULL_HANDLE;
    ++generation_;
    width_ = width;
    height_ = height;
    const VkImageUsageFlags usage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT |
                                    VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT;
    bool ok = vk::create_image(ctx_, vk::ImageKind::Tex2D, kFormat, width, height, 1, usage, target_, error);
    if (ok && !make_framebuffer(ctx_, rp_, target_.view, width, height, fb_)) {
        vk::destroy_image(ctx_, target_);  // otherwise the next call would consider the target without a framebuffer complete
        ok = (error = "multi framebuffer", false);
    }
    std::string copy_error;
    const bool kept = ok && count_ > 0 && old.image && copy_into_target(old, copy_error);
    // Release the texture before its image disappears (even if the new target was not created); without an
    // old target only count 0, no descriptor write
    bind_multi_exposure(*film_, VK_NULL_HANDLE, 0, old.image != VK_NULL_HANDLE);
    if (old_fb) vkDestroyFramebuffer(ctx_.device, old_fb, nullptr);
    vk::destroy_image(ctx_, old);
    if (!kept) {
        count_ = 0;
        ++resets_;
    }
    return ok;
}

bool MultiExposure::copy_into_target(const vk::Image& from, std::string& error) {
    vk::OneShot shot(ctx_);
    VkCommandBuffer cmd = shot.begin(error);
    if (!cmd) return false;
    vk::transition(cmd, from.image, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
    vk::transition(cmd, target_.image, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
    VkImageBlit blit{};
    blit.srcSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
    blit.srcOffsets[1] = {int32_t(from.width), int32_t(from.height), 1};
    blit.dstSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
    blit.dstOffsets[1] = {int32_t(width_), int32_t(height_), 1};
    vkCmdBlitImage(cmd, from.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, target_.image,
                   VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, &blit, VK_FILTER_LINEAR);
    // Layout as after a pass (rp_load_ and the film expect it)
    vk::transition(cmd, target_.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
    return shot.submit_and_wait(error);
}

void MultiExposure::clear() {
    count_ = 0;
    bind();
}

void MultiExposure::release() {
    count_ = 0;
    if (target_.image) bind_multi_exposure(*film_, VK_NULL_HANDLE, 0, true);  // release the texture first
    else bind();
    if (fb_) vkDestroyFramebuffer(ctx_.device, fb_, nullptr);
    fb_ = VK_NULL_HANDLE;
    vk::destroy_image(ctx_, target_);
    width_ = height_ = 0;
    ++generation_;
    ++resets_;
}

bool MultiExposure::record_add(VkCommandBuffer cmd, VkDescriptorSetLayout set0_layout, VkDescriptorSet set0,
                               const float push[8], std::string& error, const float* weights) {
    if (!target_.image) return error = "Multiple exposure: no target", false;
    if (film_layout_ != film_->set_layout()) {  // new film: pipelines for the new layout
        destroy_pipelines();
        film_layout_ = film_->set_layout();
    }
    Pipe& p = pipes_[set0_layout];
    if (!p.first) {
        VkDescriptorSetLayout layouts[2] = {set0_layout, film_->set_layout()};
        VkPushConstantRange pcr{kStages, 0, 48};  // uv mapping (vertex shader), weights (multi_exposure_src)
        VkPipelineLayoutCreateInfo plci{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};
        plci.setLayoutCount = 2;
        plci.pSetLayouts = layouts;
        plci.pushConstantRangeCount = 1;
        plci.pPushConstantRanges = &pcr;
        if (vkCreatePipelineLayout(ctx_.device, &plci, nullptr, &p.layout) != VK_SUCCESS) return error = "multi layout", false;
        if (!make_fullscreen_pipeline(ctx_, vert_, frag_, rp_, p.layout, p.first, error) ||
            !make_fullscreen_pipeline(ctx_, vert_, frag_, rp_, p.layout, p.add, error, true))
            return false;
    }
    begin_pass(cmd, count_ == 0 ? rp_ : rp_load_, fb_, width_, height_);
    vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, count_ == 0 ? p.first : p.add);
    VkDescriptorSet sets[2] = {set0, film_->set()};
    vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, p.layout, 0, 2, sets, 0, nullptr);
    static const float kAll[4] = {1.0f, 1.0f, 1.0f, 0.0f};
    float pc[12];
    std::copy(push, push + 8, pc);
    std::copy(weights ? weights : kAll, (weights ? weights : kAll) + 4, pc + 8);
    vkCmdPushConstants(cmd, p.layout, kStages, 0, 48, pc);
    vkCmdDraw(cmd, 3, 1, 0, 0);
    end_pass(cmd);  // splitting long jobs (docs/38 §13)
    ++count_;
    return true;
}

bool MultiExposure::record_fold(VkCommandBuffer cmd, VkDescriptorSetLayout set0_layout, VkDescriptorSet frame,
                                VkDescriptorSet main, const FoldParams& params, std::string& error) {
    if (!target_.image) return error = "Burst: no target", false;
    if (fold_layout_ != set0_layout) {
        destroy_pipe(fold_);
        fold_layout_ = set0_layout;
    }
    if (!fold_.add) {
        VkDescriptorSetLayoutCreateInfo none{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO};
        if (!empty_layout_ && vkCreateDescriptorSetLayout(ctx_.device, &none, nullptr, &empty_layout_) != VK_SUCCESS)
            return error = "burst set layout", false;
        // Set 1 (film) stays empty: the shader reads two scene images only, so the textures of the film do not count
        VkDescriptorSetLayout layouts[3] = {set0_layout, empty_layout_, set0_layout};
        VkPushConstantRange pcr{kStages, 0, 32 + sizeof(FoldParams)};
        VkPipelineLayoutCreateInfo plci{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};
        plci.setLayoutCount = 3;
        plci.pSetLayouts = layouts;
        plci.pushConstantRangeCount = 1;
        plci.pPushConstantRanges = &pcr;
        if (!fold_.layout && vkCreatePipelineLayout(ctx_.device, &plci, nullptr, &fold_.layout) != VK_SUCCESS)
            return error = "burst layout", false;
        if ((!fold_frag_ &&
             !make_module(ctx_, shader_sequence_fold_frag, shader_sequence_fold_frag_size, fold_frag_, error)) ||
            (!fold_.first && !make_fullscreen_pipeline(ctx_, vert_, fold_frag_, rp_, fold_.layout, fold_.first, error)) ||
            !make_fullscreen_pipeline(ctx_, vert_, fold_frag_, rp_load_, fold_.layout, fold_.add, error, true))
            return false;
    }
    const bool first = params[0] < 0.5f;
    begin_pass(cmd, first ? rp_ : rp_load_, fb_, width_, height_);
    vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, first ? fold_.first : fold_.add);
    vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, fold_.layout, 0, 1, &frame, 0, nullptr);
    vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, fold_.layout, 2, 1, &main, 0, nullptr);
    float pc[8 + std::tuple_size_v<FoldParams>] = {1, 0, 0, 0, 0, 1, 0, 0};  // uv = st
    std::copy(params.begin(), params.end(), pc + 8);
    vkCmdPushConstants(cmd, fold_.layout, kStages, 0, sizeof pc, pc);
    vkCmdDraw(cmd, 3, 1, 0, 0);
    end_pass(cmd);
    return true;
}

}  // namespace nlg::preview
