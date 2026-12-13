// Prepass of halation (module folder modules/halation/prepass/): passes halation_src and halation_blur, interface
// see halation.h.
#include "halation.h"

#include <algorithm>
#include <atomic>
#include <cmath>

#include "film/passes.h"
#include "vk/resources.h"

#include "halation_blur_frag.h"
#include "halation_src_frag.h"
#include "viewfinder_vert.h"

namespace nlg::preview {
namespace {
// Bands of the source while the viewfinder runs (docs/38 §13, round 7): within the photo the size follows the GPU time of
// the previous bands (ns per pixel of the whole image), target kBandTargetMs per band; first band 1.5 MP, then 0.2–3 MP
constexpr double kBandTargetMs = 22.0;
constexpr double kBandStartPx = 1.5e6, kBandMinPx = 0.2e6, kBandMaxPx = 3.0e6;
std::atomic<double> g_band_ns_per_px{0.0};  // 0 = nothing measured yet
}  // namespace

Halation::~Halation() {
    if (!ctx_.device) return;
    destroy_targets();
    for (auto& [l, sp] : src_pipelines_) {
        vkDestroyPipeline(ctx_.device, sp.pipeline, nullptr);
        vkDestroyPipelineLayout(ctx_.device, sp.layout, nullptr);
    }
    VkDevice d = ctx_.device;
    if (blur1_) vkDestroyPipeline(d, blur1_, nullptr);
    if (blur2_) vkDestroyPipeline(d, blur2_, nullptr);
    if (blur_layout_) vkDestroyPipelineLayout(d, blur_layout_, nullptr);
    if (pool_) vkDestroyDescriptorPool(d, pool_, nullptr);
    if (blur_set_layout_) vkDestroyDescriptorSetLayout(d, blur_set_layout_, nullptr);
    if (sampler_) vkDestroySampler(d, sampler_, nullptr);
    if (rp_r_) vkDestroyRenderPass(d, rp_r_, nullptr);
    if (rp_rg_) vkDestroyRenderPass(d, rp_rg_, nullptr);
    if (rp_r_load_) vkDestroyRenderPass(d, rp_r_load_, nullptr);
    if (vert_) vkDestroyShaderModule(d, vert_, nullptr);
    if (src_frag_) vkDestroyShaderModule(d, src_frag_, nullptr);
    if (blur_frag_) vkDestroyShaderModule(d, blur_frag_, nullptr);
}

bool Halation::enabled(const FilmSettings& s) const {
    const ModuleBaked& b = film_.tables().modules[kModule_halation];
    // Control at 0 (preset switches off, docs/33 §4): do not record the passes at all
    return b.selected && ((b.values[kBaked_halation_amount] > 0.0f && s.halation > 0.0f) || halation_base_glow(s) > 0.0f);
}

void Halation::bind_texture() {
    if (bound_ || !out_.view) return;
    bound_ = film_.set_module_texture(module_id(), out_.view, {float(factor_), float(small_w_), float(small_h_),
                                                               float(width_), float(height_)});
}

void Halation::release_texture() {
    if (!bound_) return;
    film_.set_module_texture(module_id(), VK_NULL_HANDLE, {});
    bound_ = false;
}

void Halation::destroy_targets() {
    // Unbind first so that no released view stays in the set of the film pass. Also in the destructor: FilmExtras
    // (and with it this prepass) never outlives its FilmPass (viewfinder: extras_ declared after film_ and
    // reset before the film change, fading likewise; OffscreenRenderer and tests create the FilmPass beforehand).
    release_texture();
    VkDevice d = ctx_.device;
    if (fb_src_) vkDestroyFramebuffer(d, fb_src_, nullptr);
    if (fb_mid_) vkDestroyFramebuffer(d, fb_mid_, nullptr);
    if (fb_out_) vkDestroyFramebuffer(d, fb_out_, nullptr);
    fb_src_ = fb_mid_ = fb_out_ = VK_NULL_HANDLE;
    vk::destroy_image(ctx_, src_);
    vk::destroy_image(ctx_, mid_);
    vk::destroy_image(ctx_, out_);
}

bool Halation::create_static(std::string& error) {
    if (static_ok_) return true;
    // On an error what was created stays; the next call creates only what is missing
    if (!(vert_ || make_module(ctx_, shader_viewfinder_vert, shader_viewfinder_vert_size, vert_, error)) ||
        !(src_frag_ || make_module(ctx_, shader_halation_src_frag, shader_halation_src_frag_size, src_frag_, error)) ||
        !(blur_frag_ || make_module(ctx_, shader_halation_blur_frag, shader_halation_blur_frag_size, blur_frag_, error)) ||
        !(rp_r_ || make_color_pass(ctx_, VK_FORMAT_R16_SFLOAT, rp_r_, error)) ||
        !(rp_r_load_ || make_color_pass(ctx_, VK_FORMAT_R16_SFLOAT, rp_r_load_, error, true)) ||
        !(rp_rg_ || make_color_pass(ctx_, VK_FORMAT_R16G16_SFLOAT, rp_rg_, error)))
        return false;
    VkSamplerCreateInfo sci{VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO};
    sci.magFilter = sci.minFilter = VK_FILTER_NEAREST;
    sci.addressModeU = sci.addressModeV = sci.addressModeW = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
    if (!sampler_ && vkCreateSampler(ctx_.device, &sci, nullptr, &sampler_) != VK_SUCCESS) return error = "halo sampler", false;
    VkDescriptorSetLayoutBinding b{0, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK_SHADER_STAGE_FRAGMENT_BIT, nullptr};
    VkDescriptorSetLayoutCreateInfo dslci{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO};
    dslci.bindingCount = 1;
    dslci.pBindings = &b;
    if (!blur_set_layout_ && vkCreateDescriptorSetLayout(ctx_.device, &dslci, nullptr, &blur_set_layout_) != VK_SUCCESS)
        return error = "halo set layout", false;
    VkDescriptorPoolSize ps{VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 2};
    VkDescriptorPoolCreateInfo dpci{VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO};
    dpci.maxSets = 2;
    dpci.poolSizeCount = 1;
    dpci.pPoolSizes = &ps;
    if (!pool_) {
        if (vkCreateDescriptorPool(ctx_.device, &dpci, nullptr, &pool_) != VK_SUCCESS) return error = "halo pool", false;
        VkDescriptorSetLayout layouts[2] = {blur_set_layout_, blur_set_layout_};
        VkDescriptorSet sets[2];
        VkDescriptorSetAllocateInfo dsai{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO};
        dsai.descriptorPool = pool_;
        dsai.descriptorSetCount = 2;
        dsai.pSetLayouts = layouts;
        if (vkAllocateDescriptorSets(ctx_.device, &dsai, sets) != VK_SUCCESS) {
            vkDestroyDescriptorPool(ctx_.device, pool_, nullptr);
            pool_ = VK_NULL_HANDLE;
            return error = "halo sets", false;
        }
        set_blur1_ = sets[0];
        set_blur2_ = sets[1];
    }
    VkPushConstantRange pcr{VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 0, 32};
    VkPipelineLayoutCreateInfo plci{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};
    plci.setLayoutCount = 1;
    plci.pSetLayouts = &blur_set_layout_;
    plci.pushConstantRangeCount = 1;
    plci.pPushConstantRanges = &pcr;
    if (!blur_layout_ && vkCreatePipelineLayout(ctx_.device, &plci, nullptr, &blur_layout_) != VK_SUCCESS)
        return error = "halo layout", false;
    static_ok_ = (blur1_ || make_fullscreen_pipeline(ctx_, vert_, blur_frag_, rp_rg_, blur_layout_, blur1_, error, Blend::None)) &&
                 (blur2_ || make_fullscreen_pipeline(ctx_, vert_, blur_frag_, rp_r_, blur_layout_, blur2_, error, Blend::None));
    return static_ok_;
}

bool Halation::prepare(uint32_t width, uint32_t height, float um_per_px, std::string& error) {
    // off: texture stays bound (valid intermediate images); the dispatcher skips the module via [0].x. That way the
    // right texture is already bound in the first frame after switching back on (update() before prepare() in the viewfinder).
    if (!on()) return true;
    if (!create_static(error)) return false;
    // on(): module selected, so baked values are present
    float r_um = film_.tables().modules[kModule_halation].values[kBaked_halation_radius_um];
    const float bare = halation_base_glow(film_.last_settings());
    if (bare > 0.0f) r_um += (kBareRadiusUm - r_um) * bare;
    const float r_px = r_um / um_per_px;
    uint32_t factor = r_px >= 8.0f ? 4u : (r_px >= 4.0f ? 2u : 1u);  // like PreviewRenderer._halo
    if (viewfinder_) factor *= 2;  // viewfinder: ¼ of the pixels; the halo is soft, σ stays ≥ 0.5 small pixels
    sigma1_ = 0.5f * r_px / float(factor);
    const float s2 = r_px / float(factor);
    if (s2 != sigma2_) stale_ = true;
    sigma2_ = s2;
    if (width == width_ && height == height_ && factor == factor_ && out_.image) {
        bind_texture();  // targets present: make sure they are bound (nothing else)
        return true;
    }
    destroy_targets();
    stale_ = true;
    width_ = width;
    height_ = height;
    factor_ = factor;
    small_w_ = (width + factor - 1) / factor;
    small_h_ = (height + factor - 1) / factor;
    const VkImageUsageFlags usage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
    // Error: remove everything again, otherwise the next call would take the targets (out_) without a framebuffer for finished
    if (!vk::create_image(ctx_, vk::ImageKind::Tex2D, VK_FORMAT_R16_SFLOAT, small_w_, small_h_, 1, usage, src_, error) ||
        !vk::create_image(ctx_, vk::ImageKind::Tex2D, VK_FORMAT_R16G16_SFLOAT, small_w_, small_h_, 1, usage, mid_, error) ||
        !vk::create_image(ctx_, vk::ImageKind::Tex2D, VK_FORMAT_R16_SFLOAT, small_w_, small_h_, 1, usage, out_, error)) {
        destroy_targets();
        return false;
    }
    if (!make_framebuffer(ctx_, rp_r_, src_.view, small_w_, small_h_, fb_src_) ||
        !make_framebuffer(ctx_, rp_rg_, mid_.view, small_w_, small_h_, fb_mid_) ||
        !make_framebuffer(ctx_, rp_r_, out_.view, small_w_, small_h_, fb_out_)) {
        destroy_targets();
        return error = "halo framebuffer", false;
    }
    VkDescriptorImageInfo i1{sampler_, src_.view, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
    VkDescriptorImageInfo i2{sampler_, mid_.view, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
    VkWriteDescriptorSet w[2]{};
    for (int k = 0; k < 2; ++k) {
        w[k] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET};
        w[k].dstSet = k == 0 ? set_blur1_ : set_blur2_;
        w[k].descriptorCount = 1;
        w[k].descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
        w[k].pImageInfo = k == 0 ? &i1 : &i2;
    }
    vkUpdateDescriptorSets(ctx_.device, 2, w, 0, nullptr);
    bind_texture();
    return true;
}

Halation::SrcPipeline* Halation::src_pipeline(VkDescriptorSetLayout set0_layout, std::string& error) {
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
            return error = "halo src layout", nullptr;
        if (!make_fullscreen_pipeline(ctx_, vert_, src_frag_, rp_r_, sp.layout, sp.pipeline, error, Blend::None))
            return nullptr;
    }
    return &sp;
}

void Halation::forget_pipelines() {
    for (auto& [l, sp] : src_pipelines_) {
        if (sp.pipeline) vkDestroyPipeline(ctx_.device, sp.pipeline, nullptr);
        if (sp.layout) vkDestroyPipelineLayout(ctx_.device, sp.layout, nullptr);
    }
    src_pipelines_.clear();
}

bool Halation::warm(VkDescriptorSetLayout set0_layout, std::string& error) {
    return !on() || !vert_ || src_pipeline(set0_layout, error) != nullptr;
}

bool Halation::record(VkCommandBuffer cmd, VkDescriptorSetLayout set0_layout, VkDescriptorSet set0, const float push[8],
                      std::string& error) {
    if (!on() || !out_.image) {
        stale_ = true;  // when switching back on, the old halo image is stale
        return true;
    }
    if (viewfinder_ && !stale_ && ++skip_ < 2) return true;  // viewfinder: reuse the old halo image once more
    skip_ = 0;
    stale_ = false;
    SrcPipeline* spp = src_pipeline(set0_layout, error);
    if (!spp) return false;
    SrcPipeline& sp = *spp;
    // 1: red-layer exposure, downscaled
    VkDescriptorSet sets[2] = {set0, film_.set()};
    float ps[8];
    for (int k = 0; k < 8; ++k) ps[k] = push[k];
    ps[3] = viewfinder_ && factor_ >= 2 ? 2.0f : 0.0f;  // exposures per axis and small pixel (0 = factor)
    // While the viewfinder runs (docs/38 §13): the source computes f × f exposures of the whole image (about 11 MP) for
    // every small pixel and needs 120–180 ms on the Pixel in a single job. Hence row bands, each band a job of its own.
    // Every pixel is computed as in the pass without bands (gl_FragCoord, viewport over the whole target):
    // bit-identical. The band size follows the GPU time of the previous bands (round 7), target kBandTargetMs per band.
    const bool banded = split_active();
    const uint32_t px_per_row = std::max(1u, small_w_ * factor_ * factor_);  // pixels of the whole image per row
    for (uint32_t y0 = 0; y0 < small_h_;) {
        uint32_t band = small_h_;
        if (banded) {
            const double ns = g_band_ns_per_px.load();
            const double px = ns > 0.0 ? std::clamp(kBandTargetMs * 1e6 / ns, kBandMinPx, kBandMaxPx) : kBandStartPx;
            band = std::max(1u, uint32_t(px / px_per_row));
        }
        const uint32_t y1 = std::min(small_h_, y0 + band);
        begin_pass_rows(cmd, y0 == 0 ? rp_r_ : rp_r_load_, fb_src_, small_w_, small_h_, y0, y1);
        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, sp.pipeline);
        vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, sp.layout, 0, 2, sets, 0, nullptr);
        vkCmdPushConstants(cmd, sp.layout, VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 0, 32, ps);
        vkCmdDraw(cmd, 3, 1, 0, 0);
        end_pass(cmd, "Halation: source");  // splitting long jobs (docs/38 §13)
        const double band_ms = vk::last_job_gpu_ms() > 0.0 ? vk::last_job_gpu_ms() : vk::last_job_ms();
        if (banded && band_ms > 0.0) {
            const double ns = band_ms * 1e6 / (double(y1 - y0) * px_per_row);
            const double old = g_band_ns_per_px.load();
            g_band_ns_per_px = old > 0.0 ? 0.5 * old + 0.5 * ns : ns;
        }
        y0 = y1;
    }
    // 2: horizontal, two σ
    const float p1[8] = {1, 0, sigma1_, sigma2_, 0, 0, 0, 0};
    begin_pass(cmd, rp_rg_, fb_mid_, small_w_, small_h_);
    vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, blur1_);
    vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, blur_layout_, 0, 1, &set_blur1_, 0, nullptr);
    vkCmdPushConstants(cmd, blur_layout_, VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 0, 32, p1);
    vkCmdDraw(cmd, 3, 1, 0, 0);
    end_pass(cmd, "Halation: horizontal");  // splitting long jobs (docs/38 §13)
    // 3: vertical, mix
    const float p2[8] = {0, 1, sigma1_, sigma2_, 1, 0, 0, 0};
    begin_pass(cmd, rp_r_, fb_out_, small_w_, small_h_);
    vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, blur2_);
    vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, blur_layout_, 0, 1, &set_blur2_, 0, nullptr);
    vkCmdPushConstants(cmd, blur_layout_, VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT, 0, 32, p2);
    vkCmdDraw(cmd, 3, 1, 0, 0);
    end_pass(cmd, "Halation: vertical");  // splitting long jobs (docs/38 §13)
    return true;
}

}  // namespace nlg::preview
