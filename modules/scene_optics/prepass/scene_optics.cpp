// Prepass of the light sources (module folder modules/scene_optics/prepass/): passes scene_optics_src and
// scene_optics_scale, interface see scene_optics.h.
#include "scene_optics.h"

#include <algorithm>
#include <cmath>
#include <cstdio>

#include "adj_blur_frag.h"
#include "scene_optics_scale_frag.h"
#include "scene_optics_scale_scene_frag.h"
#include "scene_optics_src_frag.h"
#include "scene_optics_sum_frag.h"
#include "scene_optics_sum_scene_frag.h"
#include "film/hue.h"
#include "film/passes.h"
#include "viewfinder_vert.h"

namespace nlg::preview {

namespace {
constexpr VkFormat kFormat = VK_FORMAT_R16G16B16A16_SFLOAT;
constexpr VkShaderStageFlags kStages = VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT;

// Bloom (FilmSettings::bloom): diffusion like lab nlg.op.diffusion, 100 % = variant C of the blind comparison of
// 2026-11-15 (strength 0.45, smallest radius 40 µm, tail r^−2.1, five Gaussian kernels with factor 3)
// "Highlights only" (FilmSettings::bloom_highlights, comparison of 2026-11-16): share k scatters only the light above Y = 1,
// the strength rises up to 0.8 (100 % = variant D of 2026-11-15)
constexpr float kBloomStrength = 0.45f, kBloomStrengthHighlights = 0.35f, kBloomRadiusUm = 40.0f, kBloomTail = 2.1f;
constexpr float kBloomThreshold = 1.0f;
constexpr int kBloomLevels = 5;
constexpr uint32_t kSumLevels = 5;  // levels of scene_optics_sum.frag (binding 1, array)

PreviewTables::SceneOp bloom_op(float bloom, float k) {
    PreviewTables::SceneOp op{"diffusion", std::min(1.0f, (kBloomStrength + kBloomStrengthHighlights * k) * bloom), {}, {}};
    double sum = 0.0;
    std::vector<double> w;
    for (int i = 0; i < kBloomLevels; ++i) {
        const double r = kBloomRadiusUm * std::pow(3.0, i);
        op.radii_um.push_back(static_cast<float>(r));
        w.push_back(std::pow(r, 2.0 - kBloomTail));
        sum += w.back();
    }
    for (double x : w) op.weights.push_back(static_cast<float>(x / sum));
    return op;
}

// Bloom tint (FilmSettings::bloom_tint, docs/39 §21): factor per channel (linear sRGB) on the scattered light,
// mix(1, hue, strength), normalized to brightness Y = 1. Color and strength only from the control, never from the image.
std::array<float, 3> bloom_tint(float amount, float hue_deg) {
    const float a = std::clamp(amount, 0.0f, 1.0f);
    if (a <= 0.0f) return {1.0f, 1.0f, 1.0f};
    const std::array<float, 3> c = hue_rgb(hue_deg);
    std::array<float, 3> t{};
    for (int i = 0; i < 3; ++i) t[size_t(i)] = 1.0f + a * (c[size_t(i)] - 1.0f);
    const float y = 0.2126f * t[0] + 0.7152f * t[1] + 0.0722f * t[2];
    for (float& v : t) v /= std::max(y, 1e-3f);
    return t;
}
}  // namespace

SceneOptics::~SceneOptics() {
    if (!ctx_.device) return;
    bokeh_ = nullptr;  // owned by the viewfinder and may already be destroyed here
    destroy_targets();
    destroy_scene_pipelines();
    VkDevice d = ctx_.device;
    for (VkPipeline p : {scale_, scale_add_, blur_, blur_add_, sum_})
        if (p) vkDestroyPipeline(d, p, nullptr);
    if (layout_) vkDestroyPipelineLayout(d, layout_, nullptr);
    if (sum_layout_) vkDestroyPipelineLayout(d, sum_layout_, nullptr);
    if (sum_set_layout_) vkDestroyDescriptorSetLayout(d, sum_set_layout_, nullptr);
    if (pool_) vkDestroyDescriptorPool(d, pool_, nullptr);
    if (set_layout_) vkDestroyDescriptorSetLayout(d, set_layout_, nullptr);
    if (sampler_) vkDestroySampler(d, sampler_, nullptr);
    for (VkRenderPass rp : {rp_, rp_load_})
        if (rp) vkDestroyRenderPass(d, rp, nullptr);
    for (VkShaderModule m : {vert_, src_frag_, scale_frag_, blur_frag_, sum_frag_, scale_scene_frag_, sum_scene_frag_})
        if (m) vkDestroyShaderModule(d, m, nullptr);
}

bool SceneOptics::create_static(std::string& error) {
    if (static_ok_) return true;
    // On an error what was created stays; the next call creates only what is missing
    if (!(vert_ || make_module(ctx_, shader_viewfinder_vert, shader_viewfinder_vert_size, vert_, error)) ||
        !(src_frag_ ||
          make_module(ctx_, shader_scene_optics_src_frag, shader_scene_optics_src_frag_size, src_frag_, error)) ||
        !(scale_frag_ ||
          make_module(ctx_, shader_scene_optics_scale_frag, shader_scene_optics_scale_frag_size, scale_frag_, error)) ||
        !(blur_frag_ || make_module(ctx_, shader_adj_blur_frag, shader_adj_blur_frag_size, blur_frag_, error)) ||
        !(sum_frag_ ||
          make_module(ctx_, shader_scene_optics_sum_frag, shader_scene_optics_sum_frag_size, sum_frag_, error)) ||
        !(scale_scene_frag_ || make_module(ctx_, shader_scene_optics_scale_scene_frag,
                                           shader_scene_optics_scale_scene_frag_size, scale_scene_frag_, error)) ||
        !(sum_scene_frag_ || make_module(ctx_, shader_scene_optics_sum_scene_frag,
                                         shader_scene_optics_sum_scene_frag_size, sum_scene_frag_, error)) ||
        !(rp_ || make_color_pass(ctx_, kFormat, rp_, error)) || !(rp_load_ || make_color_pass(ctx_, kFormat, rp_load_, error, true)))
        return false;
    VkSamplerCreateInfo sci{VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO};
    sci.magFilter = sci.minFilter = VK_FILTER_LINEAR;  // resampling like ndimage.zoom(order=1)
    sci.addressModeU = sci.addressModeV = sci.addressModeW = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
    if (!sampler_ && vkCreateSampler(ctx_.device, &sci, nullptr, &sampler_) != VK_SUCCESS) return error = "optics sampler", false;
    VkDescriptorSetLayoutBinding b{0, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK_SHADER_STAGE_FRAGMENT_BIT, nullptr};
    VkDescriptorSetLayoutCreateInfo dslci{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO};
    dslci.bindingCount = 1;
    dslci.pBindings = &b;
    if (!set_layout_ && vkCreateDescriptorSetLayout(ctx_.device, &dslci, nullptr, &set_layout_) != VK_SUCCESS)
        return error = "optics set layout", false;
    VkPushConstantRange pcr{kStages, 0, 64};  // 8 values per draw, plus tint and white (scene_optics_scale.frag)
    VkPipelineLayoutCreateInfo plci{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};
    plci.setLayoutCount = 1;
    plci.pSetLayouts = &set_layout_;
    plci.pushConstantRangeCount = 1;
    plci.pPushConstantRanges = &pcr;
    if (!layout_ && vkCreatePipelineLayout(ctx_.device, &plci, nullptr, &layout_) != VK_SUCCESS)
        return error = "optics layout", false;
    // scene_optics_sum: block input (binding 0) and the levels (binding 1, array); 80 bytes of push constants
    const VkDescriptorSetLayoutBinding sb[2] = {
        {0, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK_SHADER_STAGE_FRAGMENT_BIT, nullptr},
        {1, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, kSumLevels, VK_SHADER_STAGE_FRAGMENT_BIT, nullptr}};
    dslci.bindingCount = 2;
    dslci.pBindings = sb;
    if (!sum_set_layout_ && vkCreateDescriptorSetLayout(ctx_.device, &dslci, nullptr, &sum_set_layout_) != VK_SUCCESS)
        return error = "optics sum set layout", false;
    VkPushConstantRange spcr{kStages, 0, 80};
    plci.pSetLayouts = &sum_set_layout_;
    plci.pPushConstantRanges = &spcr;
    if (!sum_layout_ && vkCreatePipelineLayout(ctx_.device, &plci, nullptr, &sum_layout_) != VK_SUCCESS)
        return error = "optics sum layout", false;
    static_ok_ = (scale_ || make_fullscreen_pipeline(ctx_, vert_, scale_frag_, rp_, layout_, scale_, error)) &&
                 (scale_add_ || make_fullscreen_pipeline(ctx_, vert_, scale_frag_, rp_, layout_, scale_add_, error, true)) &&
                 (blur_ || make_fullscreen_pipeline(ctx_, vert_, blur_frag_, rp_, layout_, blur_, error)) &&
                 (blur_add_ || make_fullscreen_pipeline(ctx_, vert_, blur_frag_, rp_, layout_, blur_add_, error, true)) &&
                 (sum_ || make_fullscreen_pipeline(ctx_, vert_, sum_frag_, rp_, sum_layout_, sum_, error));
    return static_ok_;
}

bool SceneOptics::make_target(Target& t, uint32_t w, uint32_t h, std::string& error) {
    const VkImageUsageFlags usage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
    if (!vk::create_image(ctx_, vk::ImageKind::Tex2D, kFormat, w, h, 1, usage, t.image, error)) return false;
    if (!make_framebuffer(ctx_, rp_, t.image.view, w, h, t.fb)) return error = "optics framebuffer", false;
    VkDescriptorSetAllocateInfo dsai{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO};
    dsai.descriptorPool = pool_;
    dsai.descriptorSetCount = 1;
    dsai.pSetLayouts = &set_layout_;
    if (vkAllocateDescriptorSets(ctx_.device, &dsai, &t.set) != VK_SUCCESS) return error = "optics set", false;
    VkDescriptorImageInfo info{sampler_, t.image.view, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
    VkWriteDescriptorSet w2{VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET};
    w2.dstSet = t.set;
    w2.descriptorCount = 1;
    w2.descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
    w2.pImageInfo = &info;
    vkUpdateDescriptorSets(ctx_.device, 1, &w2, 0, nullptr);
    return true;
}

// Sets of scene_optics_sum for both block inputs (s0, s1); unused levels repeat the last one (weight 0)
bool SceneOptics::make_sum_sets(Op& op, std::string& error) {
    const VkDescriptorSetLayout layouts[2] = {sum_set_layout_, sum_set_layout_};
    VkDescriptorSetAllocateInfo dsai{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO};
    dsai.descriptorPool = pool_;
    dsai.descriptorSetCount = 2;
    dsai.pSetLayouts = layouts;
    if (vkAllocateDescriptorSets(ctx_.device, &dsai, op.sum) != VK_SUCCESS) return error = "optics sum set", false;
    VkDescriptorImageInfo levels[kSumLevels];
    for (uint32_t k = 0; k < kSumLevels; ++k)
        levels[k] = {sampler_, op.comps[std::min<size_t>(k, op.comps.size() - 1)].a.image.view,
                     VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
    for (int i = 0; i < 2; ++i) {
        // direct_: no s0, the sum reads the scene (binding 0 unused, any valid view)
        const VkImageView v = i ? s1_.image.view : direct_ ? levels[0].imageView : s0_.image.view;
        const VkDescriptorImageInfo in{sampler_, v, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
        VkWriteDescriptorSet w[2] = {{VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET}, {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET}};
        w[0].dstSet = w[1].dstSet = op.sum[i];
        w[0].descriptorType = w[1].descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
        w[0].descriptorCount = 1;
        w[0].pImageInfo = &in;
        w[1].dstBinding = 1;
        w[1].descriptorCount = kSumLevels;
        w[1].pImageInfo = levels;
        vkUpdateDescriptorSets(ctx_.device, 2, w, 0, nullptr);
    }
    return true;
}

void SceneOptics::destroy_target(Target& t) {
    if (t.fb) vkDestroyFramebuffer(ctx_.device, t.fb, nullptr);
    t.fb = VK_NULL_HANDLE;
    t.set = VK_NULL_HANDLE;  // released with the pool
    vk::destroy_image(ctx_, t.image);
}

void SceneOptics::bind_output(VkImageView view) {
    if (view == bound_view_) return;
    // On an error bound_view_ stays empty: pack_scene_optics then reads bound = false, the film the scene light
    bound_view_ = film_.set_module_texture(module_id(), view, {}) ? view : VK_NULL_HANDLE;
}

void SceneOptics::destroy_targets() {
    // Unbind first so that no released view stays in the set of the film pass (like Halation::destroy_targets)
    bind_output(VK_NULL_HANDLE);
    if (bokeh_) bokeh_->forget_views();  // reads s0_ and writes s1_
    for (Target* t : {&s0_, &s1_, &tmp_}) destroy_target(*t);
    for (auto& op : ops_)
        for (auto& c : op.comps) {
            destroy_target(c.a);
            destroy_target(c.b);
        }
    if (pool_) vkDestroyDescriptorPool(ctx_.device, pool_, nullptr);
    pool_ = VK_NULL_HANDLE;
}

bool SceneOptics::prepare(uint32_t width, uint32_t height, float um_per_px, std::string& error) {
    const PreviewTables& t = film_.tables();
    const float bloom = ops_on_ ? film_.last_settings().bloom : 0.0f;
    const float bloom_k = std::clamp(film_.last_settings().bloom_highlights, 0.0f, 1.0f);
    const std::array<float, 3> tint = bloom_tint(film_.last_settings().bloom_tint, film_.last_settings().bloom_tint_hue);
    // Neutral bloom: white of the scene light; the viewfinder gets the camera image already white-balanced (D65)
    const std::array<float, 3> white = film_.last_settings().camera_input ? std::array<float, 3>{0.95047f, 1.0f, 1.08883f}
                                                                          : t.scene_white_xyz;
    const std::array<float, 4> neutral{white[0], white[1], white[2],
                                       std::clamp(film_.last_settings().bloom_neutral, 0.0f, 1.0f)};
    std::vector<PreviewTables::SceneOp> scene_ops;
    if (ops_on_) scene_ops = t.scene_ops;
    if (bloom > 0.0f) scene_ops.push_back(bloom_op(bloom, bloom_k));
    bool any = false;
    for (const auto& op : scene_ops) any = any || op.amount > 0.0f;
#if NLG_BOKEH
    const bool want_bokeh = bokeh_ && bokeh_params_ && bokeh_params_->on && !bokeh_params_->depth.empty();
#else
    const bool want_bokeh = false;
#endif
    if (!any && !want_bokeh) {
        active_ = false;
        bokeh_active_ = false;
        bind_output(VK_NULL_HANDLE);  // targets stay; the film reads the scene light itself
        return true;
    }
    // Bokeh reads the scene light from s0 and writes to s1; the blocks then start at s1 (instead of s0), the
    // result lies in s0 or s1 after all blocks. Without bokeh everything stays as before.
    auto finish = [&]() {
        bokeh_active_ = false;
#if NLG_BOKEH
        if (want_bokeh) {
            if (!bokeh_->prepare(width_, height_, um_, *bokeh_params_, s0_.image.view, s1_.image.view, error)) return false;
            bokeh_active_ = bokeh_->active();
        }
#endif
        if (!bokeh_active_ && ops_.empty()) {  // bokeh without visible blur: the film reads the scene light itself
            bind_output(VK_NULL_HANDLE);
            return true;
        }
        const size_t start = bokeh_active_ ? 1 : 0;
        bind_output((start + ops_.size()) % 2 ? s1_.image.view : s0_.image.view);
        return true;
    };
    // Scene light read directly (MOD-02); the block list (direct_ops_) is the same while the targets stay
    const bool may_direct = !want_bokeh && !film_.last_settings().camera_input;
    if (active_ && width == width_ && height == height_ && um_per_px == um_ && bloom_ == (bloom > 0.0f) &&
        built_ops_on_ == ops_on_ && direct_ == (may_direct && direct_ops_)) {
        if (bloom_) {  // controls: only the weights, targets stay
            Op& op = ops_.back();
            op.amount = scene_ops.back().amount;
            op.highlights = bloom_k;
            op.tint = tint;
            op.neutral = neutral;
            for (Comp& c : op.comps) c.gain = op.amount * c.weight;
        }
        return finish();
    }
    if (!create_static(error)) return false;
    destroy_targets();
    // Until all targets exist: inactive and nothing bound, otherwise an error below would leave active targets
    // without a framebuffer
    active_ = false;
    ops_.clear();  // destroy_targets has already unbound the result
    width_ = width;
    height_ = height;
    um_ = um_per_px;
    bloom_ = bloom > 0.0f;
    built_ops_on_ = ops_on_;
    bool need_tmp = false;
    uint32_t small = 0, sums = 0;
    for (const auto& so : scene_ops) {
        if (so.amount <= 0.0f) continue;
        // Bloom (always last) downscaled from σ > 4 px: soft enough, and the full levels cost the most in the viewfinder;
        // light sources and diffusion stay at the limit of the lab
        const bool is_bloom = bloom_ && &so == &scene_ops.back();
        Op op;
        op.amount = so.amount;
        if (is_bloom) {
            op.highlights = bloom_k;
            op.tint = tint;
            op.neutral = neutral;
        }
        for (size_t k = 0; k < so.radii_um.size(); ++k) {
            Comp c;
            const float sigma = so.radii_um[k] / um_per_px;
            c.weight = k < so.weights.size() ? so.weights[k] : 0.0f;
            c.gain = so.amount * c.weight;
            // Bloom always via targets of its own: there the mask "highlights only" acts while resampling, also at full size
            if (is_bloom || sigma > 12.0f) {  // compute downscaled (optics_film._blur): output size like ndimage.zoom
                c.small = true;
                c.factor = !is_bloom ? static_cast<uint32_t>(sigma / 6.0f)
                           : sigma > 4.0f ? std::max(2u, static_cast<uint32_t>(sigma / 3.0f)) : 1u;
                c.w = std::max(1u, static_cast<uint32_t>(std::nearbyint(double(width) / c.factor)));
                c.h = std::max(1u, static_cast<uint32_t>(std::nearbyint(double(height) / c.factor)));
                c.sigma = sigma / float(c.factor);
                small += 2;
            } else {
                c.sigma = sigma;
                need_tmp = need_tmp || sigma >= 0.15f;
            }
            op.comps.push_back(c);
        }
        op.summed = !op.comps.empty() && op.comps.size() <= kSumLevels &&
                    std::all_of(op.comps.begin(), op.comps.end(), [](const Comp& c) { return c.small; });
        if (op.summed) sums += 2;
        ops_.push_back(std::move(op));
    }
    direct_ops_ = ops_.size() == 1 && ops_[0].summed;
    direct_ = may_direct && direct_ops_;
    VkDescriptorPoolSize ps{VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 3 + small + sums * (1 + kSumLevels)};
    VkDescriptorPoolCreateInfo dpci{VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO};
    dpci.maxSets = 3 + small + sums;
    dpci.poolSizeCount = 1;
    dpci.pPoolSizes = &ps;
    if (vkCreateDescriptorPool(ctx_.device, &dpci, nullptr, &pool_) != VK_SUCCESS) return error = "optics pool", false;
    if ((!direct_ && !make_target(s0_, width, height, error)) || !make_target(s1_, width, height, error)) return false;
    if (need_tmp && !make_target(tmp_, width, height, error)) return false;
    for (auto& op : ops_)
        for (auto& c : op.comps)
            if (c.small && (!make_target(c.a, c.w, c.h, error) || !make_target(c.b, c.w, c.h, error))) return false;
    for (auto& op : ops_)
        if (op.summed && !make_sum_sets(op, error)) return false;
    active_ = true;
    {  // TEMP MOD02
        size_t bytes = 0;
        for (const Target* t : {&s0_, &s1_, &tmp_}) if (t->image.image) bytes += size_t(width) * height * 8;
        for (auto& op : ops_) for (auto& c : op.comps) if (c.small) bytes += size_t(c.w) * c.h * 16;
        std::printf("MOD02 %ux%u direct=%d bytes=%zu\n", width, height, int(direct_), bytes);
    }
    return finish();
}

void SceneOptics::draw(VkCommandBuffer cmd, const char* label, VkRenderPass rp, const Target& dst, uint32_t w,
                       uint32_t h, VkPipeline pipe, VkPipelineLayout layout, VkDescriptorSet src, const float push[8],
                       const float* tint, const float* neutral) {
    float all[16] = {push[0], push[1], push[2], push[3], push[4], push[5], push[6], push[7],
                     1.0f, 1.0f, 1.0f, 0.0f, 0.0f, 1.0f, 0.0f, 0.0f};
    if (tint) for (int i = 0; i < 3; ++i) all[8 + i] = tint[i], all[11] = 1.0f;
    if (neutral) for (int i = 0; i < 4; ++i) all[12 + i] = neutral[i];
    begin_pass(cmd, rp, dst.fb, w, h);
    vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipe);
    vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, layout, 0, 1, &src, 0, nullptr);
    vkCmdPushConstants(cmd, layout, kStages, 0, sizeof all, all);
    vkCmdDraw(cmd, 3, 1, 0, 0);
    end_pass(cmd, label);  // splitting long jobs (docs/38 §13)
}

SceneOptics::ScenePipelines* SceneOptics::src_pipeline(VkDescriptorSetLayout set0_layout, std::string& error) {
    ScenePipelines& sp = src_pipelines_[set0_layout];
    // Layout {input image, film set[, levels]}; push: uv mapping (src) or the values of the pass plus the mapping
    auto make = [&](SrcPipeline& p, VkShaderModule frag, VkDescriptorSetLayout extra, uint32_t push_bytes,
                    const char* what) {
        if (p.pipeline) return true;
        VkDescriptorSetLayout layouts[3] = {set0_layout, film_.set_layout(), extra};
        VkPushConstantRange pcr{kStages, 0, push_bytes};
        VkPipelineLayoutCreateInfo plci{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};
        plci.setLayoutCount = extra ? 3 : 2;
        plci.pSetLayouts = layouts;
        plci.pushConstantRangeCount = 1;
        plci.pPushConstantRanges = &pcr;
        if (!p.layout && vkCreatePipelineLayout(ctx_.device, &plci, nullptr, &p.layout) != VK_SUCCESS)
            return error = what, false;
        return make_fullscreen_pipeline(ctx_, vert_, frag, rp_, p.layout, p.pipeline, error);
    };
    const bool ok = direct_ ? make(sp.down, scale_scene_frag_, VK_NULL_HANDLE, 96, "optics down layout") &&
                                  make(sp.sum, sum_scene_frag_, sum_set_layout_, 112, "optics sum layout")
                            : make(sp.src, src_frag_, VK_NULL_HANDLE, 32, "optics src layout");
    return ok ? &sp : nullptr;
}

void SceneOptics::destroy_scene_pipelines() {
    for (auto& [l, sp] : src_pipelines_)
        for (SrcPipeline* p : {&sp.src, &sp.down, &sp.sum}) {
            if (p->pipeline) vkDestroyPipeline(ctx_.device, p->pipeline, nullptr);
            if (p->layout) vkDestroyPipelineLayout(ctx_.device, p->layout, nullptr);
        }
    src_pipelines_.clear();
}

void SceneOptics::forget_pipelines() { destroy_scene_pipelines(); }

bool SceneOptics::warm(VkDescriptorSetLayout set0_layout, std::string& error) {
    return !active_ || src_pipeline(set0_layout, error) != nullptr;
}

bool SceneOptics::record(VkCommandBuffer cmd, VkDescriptorSetLayout set0_layout, VkDescriptorSet set0, const float push[8],
                         std::string& error) {
    if (!enabled(film_.last_settings())) return true;
    ScenePipelines* spp = src_pipeline(set0_layout, error);
    if (!spp) return false;
    ScenePipelines& sp = *spp;
    if (!direct_) {  // scene light at output size (with the uv mapping of the caller)
        begin_pass(cmd, rp_, s0_.fb, width_, height_);
        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, sp.src.pipeline);
        VkDescriptorSet sets[2] = {set0, film_.set()};
        vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, sp.src.layout, 0, 2, sets, 0, nullptr);
        vkCmdPushConstants(cmd, sp.src.layout, kStages, 0, 32, push);
        vkCmdDraw(cmd, 3, 1, 0, 0);
        end_pass(cmd, "Optics: scene light");  // splitting long jobs (docs/38 §13)
    }

    // Bokeh in the viewfinder: scene light from s0 → s1, then the blocks from s1
    size_t start = 0;
#if NLG_BOKEH
    if (bokeh_active_) {
        if (!bokeh_->record(cmd, push, error)) return false;
        start = 1;
    }
#endif
    const float W = float(width_), H = float(height_);
    // Light prescaled in the textures: scale the threshold along
    const float threshold = kBloomThreshold * optics_prescale(film_.last_settings());
    for (size_t k = 0; k < ops_.size(); ++k) {
        const Op& op = ops_[k];
        const Target& in = (k + start) % 2 ? s1_ : s0_;
        const Target& out = (k + start) % 2 ? s0_ : s1_;
        // Remainder of the light: (1 − a) · L, with mask L − a · m · L (only the scattered share is missing afterwards)
        const float copy_plain[8] = {1, 1, W, H, 1.0f - op.amount, 0, 0, 0};
        const float copy_masked[8] = {1, 1, W, H, op.amount, op.highlights, threshold, 1};
        const float* copy = op.highlights > 0.0f ? copy_masked : copy_plain;
        if (!op.summed) draw(cmd, "Optics: copy", rp_, out, width_, height_, scale_, layout_, in.set, copy);
        for (const Comp& c : op.comps) {
            if (!c.small && c.sigma < 0.15f) {  // without blur
                const float add[8] = {1, 1, W, H, c.gain, 0, 0, 0};
                draw(cmd, "Optics: add", rp_load_, out, width_, height_, scale_add_, layout_, in.set, add);
            } else if (!c.small) {
                const float ph[8] = {1, 0, c.sigma, c.sigma, c.sigma, 0, 0, 0};
                const float pv[8] = {0, 1, c.sigma, c.sigma, c.sigma, c.gain, 1, 0};
                draw(cmd, "Optics: horizontal full", rp_, tmp_, width_, height_, blur_, layout_, in.set, ph);
                draw(cmd, "Optics: vertical full", rp_load_, out, width_, height_, blur_add_, layout_, tmp_.set, pv);
            } else {
                const float sw = float(c.w), sh = float(c.h);
                const float down[8] = {(W - 1) / std::max(sw - 1, 1.0f), (H - 1) / std::max(sh - 1, 1.0f), W, H, 1,
                                       op.highlights, threshold, 0};
                const float ph[8] = {1, 0, c.sigma, c.sigma, c.sigma, 0, 0, 0};
                const float pv[8] = {0, 1, c.sigma, c.sigma, c.sigma, 0, 0, 0};
                const float up[8] = {(sw - 1) / std::max(W - 1, 1.0f), (sh - 1) / std::max(H - 1, 1.0f), sw, sh, c.gain, 0, 0, 0};
                if (direct_) {  // the downscale reads the scene light (MOD-02): values of the pass, tint/white off, mapping
                    float all[24] = {down[0], down[1], down[2], down[3], down[4], down[5], down[6], down[7],
                                     1, 1, 1, 0, 0, 1, 0, 0};
                    std::copy(push, push + 8, all + 16);
                    begin_pass(cmd, rp_, c.a.fb, c.w, c.h);
                    vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, sp.down.pipeline);
                    VkDescriptorSet sets[2] = {set0, film_.set()};
                    vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, sp.down.layout, 0, 2, sets, 0, nullptr);
                    vkCmdPushConstants(cmd, sp.down.layout, kStages, 0, sizeof all, all);
                    vkCmdDraw(cmd, 3, 1, 0, 0);
                    end_pass(cmd, "Optics: downscale");
                } else {
                    draw(cmd, "Optics: downscale", rp_, c.a, c.w, c.h, scale_, layout_, in.set, down);
                }
                draw(cmd, "Optics: horizontal small", rp_, c.b, c.w, c.h, blur_, layout_, c.a.set, ph);
                draw(cmd, "Optics: vertical small", rp_, c.a, c.w, c.h, blur_, layout_, c.b.set, pv);
                if (op.summed) continue;
                const bool tinted = op.tint[0] != 1.0f || op.tint[1] != 1.0f || op.tint[2] != 1.0f;
                draw(cmd, "Optics: upscale", rp_load_, out, width_, height_, scale_add_, layout_, c.a.set, up,
                     tinted ? op.tint.data() : nullptr,
                     op.neutral[3] > 0.0f ? op.neutral.data() : nullptr);
            }
        }
        if (op.summed) {  // remainder of the light and all upscaled levels in one pass
            float pc[28] = {copy[4], copy[5], copy[6], copy[7]};
            for (size_t i = 0; i < op.comps.size(); ++i) pc[4 + i] = op.comps[i].gain;
            pc[9] = float(op.comps.size());
            pc[10] = W;  // output size, read only by the direct variant
            pc[11] = H;
            const bool tinted = op.tint[0] != 1.0f || op.tint[1] != 1.0f || op.tint[2] != 1.0f;
            for (int i = 0; i < 3; ++i) pc[12 + i] = op.tint[size_t(i)];
            pc[15] = tinted ? 1.0f : 0.0f;
            for (int i = 0; i < 4; ++i) pc[16 + i] = op.neutral[size_t(i)];
            begin_pass(cmd, rp_, out.fb, width_, height_);
            if (direct_) {  // block input = scene light (MOD-02); levels in set 2, mapping after the values
                std::copy(push, push + 8, pc + 20);
                vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, sp.sum.pipeline);
                VkDescriptorSet sets[3] = {set0, film_.set(), op.sum[0]};
                vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, sp.sum.layout, 0, 3, sets, 0, nullptr);
                vkCmdPushConstants(cmd, sp.sum.layout, kStages, 0, sizeof pc, pc);
            } else {
                vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, sum_);
                vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, sum_layout_, 0, 1,
                                        &op.sum[&in == &s1_ ? 1 : 0], 0, nullptr);
                vkCmdPushConstants(cmd, sum_layout_, kStages, 0, 80, pc);
            }
            vkCmdDraw(cmd, 3, 1, 0, 0);
            end_pass(cmd, "Optics: sum");
        }
    }
    return true;
}

}  // namespace nlg::preview
