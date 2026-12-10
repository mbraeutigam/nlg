#include "film/view_bokeh.h"

#include <algorithm>
#include <android/log.h>
#include <cmath>

#include "develop/bokeh.h"
#include "film/pack.h"  // float_to_half
#include "film/passes.h"
#include "vfbokeh_comp_frag.h"
#include "vfbokeh_conv_frag.h"
#include "vfbokeh_down_frag.h"
#include "vfbokeh_layer_frag.h"
#include "vfbokeh_norm_frag.h"
#include "vfbokeh_prep_frag.h"
#include "viewfinder_vert.h"

namespace nlg::preview {

namespace {
constexpr VkFormat kFormat = VK_FORMAT_R16G16B16A16_SFLOAT;
constexpr VkShaderStageFlags kStages = VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT;
constexpr uint32_t kPush = 96;  // six vec4 like Params in vfbokeh_common.glsl
constexpr int kMinFactor = 4;    // convolution never finer than ¼ of the output size (speed in the viewfinder); also the grid of the sums
constexpr int kMaxKernel = 4;    // largest kernel radius in the reduced grid; larger circles get a coarser factor
constexpr int kSideLayers = 4;   // layers per side of the focal plane (9 in total with the focal plane; speed versus steps in the image). Since
                                 // the hard assignment (docs/39 §17.6) 4 instead of 2: smaller jumps between the layers
constexpr float kSharpPx = 1.5f;  // smaller blur circles stay sharp (full resolution)
}  // namespace

// Makes b a host buffer of at least bytes (for a copy in record()); reused while large enough
static bool ensure_staging(const vk::Context& ctx, vk::Buffer& b, size_t bytes, std::string& error) {
    if (b.size >= bytes) return true;
    vk::destroy_buffer(ctx, b);
    return vk::create_host_buffer(ctx, bytes, VK_BUFFER_USAGE_TRANSFER_SRC_BIT, b, error);
}

// Copies a host buffer into the whole image in cmd; the old content is discarded (layout UNDEFINED)
static void copy_to_image(VkCommandBuffer cmd, const vk::Buffer& src, const vk::Image& dst) {
    vk::transition(cmd, dst.image, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
    VkBufferImageCopy region{};
    region.imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
    region.imageExtent = {dst.width, dst.height, 1};
    vkCmdCopyBufferToImage(cmd, src.buffer, dst.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, &region);
    vk::transition(cmd, dst.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
}

ViewBokeh::~ViewBokeh() {
    if (!ctx_.device || ctx_.hung) return;  // hung: the GPU may still use the objects, leak (vk::Context::hung)
    destroy_dynamic();
    VkDevice d = ctx_.device;
    for (VkPipeline p : {layer_, conv_, comp_, norm_, down_, prep_})
        if (p) vkDestroyPipeline(d, p, nullptr);
    vk::destroy_buffer(ctx_, depth_staging_);
    vk::destroy_buffer(ctx_, kernel_staging_);
    if (layout_) vkDestroyPipelineLayout(d, layout_, nullptr);
    if (set_layout_) vkDestroyDescriptorSetLayout(d, set_layout_, nullptr);
    if (sampler_) vkDestroySampler(d, sampler_, nullptr);
    for (VkRenderPass rp : {rp_, rp2_})
        if (rp) vkDestroyRenderPass(d, rp, nullptr);
    for (VkShaderModule m : {vert_, layer_frag_, conv_frag_, comp_frag_, norm_frag_, down_frag_, prep_frag_})
        if (m) vkDestroyShaderModule(d, m, nullptr);
}

bool ViewBokeh::create_static(std::string& error) {
    if (static_ok_) return true;
    // On an error what was created stays; the next call creates only what is missing
    if (!(vert_ || make_module(ctx_, shader_viewfinder_vert, shader_viewfinder_vert_size, vert_, error)) ||
        !(layer_frag_ || make_module(ctx_, shader_vfbokeh_layer_frag, shader_vfbokeh_layer_frag_size, layer_frag_, error)) ||
        !(conv_frag_ || make_module(ctx_, shader_vfbokeh_conv_frag, shader_vfbokeh_conv_frag_size, conv_frag_, error)) ||
        !(comp_frag_ || make_module(ctx_, shader_vfbokeh_comp_frag, shader_vfbokeh_comp_frag_size, comp_frag_, error)) ||
        !(norm_frag_ || make_module(ctx_, shader_vfbokeh_norm_frag, shader_vfbokeh_norm_frag_size, norm_frag_, error)) ||
        !(down_frag_ || make_module(ctx_, shader_vfbokeh_down_frag, shader_vfbokeh_down_frag_size, down_frag_, error)) ||
        !(prep_frag_ || make_module(ctx_, shader_vfbokeh_prep_frag, shader_vfbokeh_prep_frag_size, prep_frag_, error)) ||
        !(rp_ || make_color_pass(ctx_, kFormat, rp_, error)) || !(rp2_ || make_color_pass_mrt(ctx_, kFormat, 2, rp2_, error)))
        return false;
    VkSamplerCreateInfo sci{VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO};
    sci.magFilter = sci.minFilter = VK_FILTER_LINEAR;
    sci.addressModeU = sci.addressModeV = sci.addressModeW = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
    if (!sampler_ && vkCreateSampler(ctx_.device, &sci, nullptr, &sampler_) != VK_SUCCESS) return error = "bokeh sampler", false;
    VkDescriptorSetLayoutBinding b[6];
    for (uint32_t i = 0; i < 6; ++i) b[i] = {i, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK_SHADER_STAGE_FRAGMENT_BIT, nullptr};
    VkDescriptorSetLayoutCreateInfo dslci{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO};
    dslci.bindingCount = 6;
    dslci.pBindings = b;
    if (!set_layout_ && vkCreateDescriptorSetLayout(ctx_.device, &dslci, nullptr, &set_layout_) != VK_SUCCESS)
        return error = "bokeh set layout", false;
    VkPushConstantRange pcr{kStages, 0, kPush};
    VkPipelineLayoutCreateInfo plci{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};
    plci.setLayoutCount = 1;
    plci.pSetLayouts = &set_layout_;
    plci.pushConstantRangeCount = 1;
    plci.pPushConstantRanges = &pcr;
    if (!layout_ && vkCreatePipelineLayout(ctx_.device, &plci, nullptr, &layout_) != VK_SUCCESS)
        return error = "bokeh layout", false;
    static_ok_ = (layer_ || make_fullscreen_pipeline(ctx_, vert_, layer_frag_, rp_, layout_, layer_, error, Blend::None)) &&
                 (conv_ || make_fullscreen_pipeline(ctx_, vert_, conv_frag_, rp2_, layout_, conv_, error, Blend::None, 2)) &&
                 (comp_ || make_fullscreen_pipeline(ctx_, vert_, comp_frag_, rp2_, layout_, comp_, error, Blend::None, 2)) &&
                 (norm_ || make_fullscreen_pipeline(ctx_, vert_, norm_frag_, rp_, layout_, norm_, error, Blend::None)) &&
                 (down_ || make_fullscreen_pipeline(ctx_, vert_, down_frag_, rp_, layout_, down_, error, Blend::None)) &&
                 (prep_ || make_fullscreen_pipeline(ctx_, vert_, prep_frag_, rp_, layout_, prep_, error, Blend::None));
    return static_ok_;
}

bool ViewBokeh::make_target(Target& t, uint32_t w, uint32_t h, std::string& error) {
    const VkImageUsageFlags usage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
    if (!vk::create_image(ctx_, vk::ImageKind::Tex2D, kFormat, w, h, 1, usage, t.image, error)) return false;
    if (!make_framebuffer(ctx_, rp_, t.image.view, w, h, t.fb)) return error = "bokeh framebuffer", false;
    return true;
}

bool ViewBokeh::make_pair(Pair& t, uint32_t w, uint32_t h, std::string& error) {
    const VkImageUsageFlags usage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
    if (!vk::create_image(ctx_, vk::ImageKind::Tex2D, kFormat, w, h, 1, usage, t.c, error) ||
        !vk::create_image(ctx_, vk::ImageKind::Tex2D, kFormat, w, h, 1, usage, t.a, error))
        return false;
    const VkImageView views[2] = {t.c.view, t.a.view};
    if (!make_framebuffer_mrt(ctx_, rp2_, views, 2, w, h, t.fb)) return error = "bokeh framebuffer", false;
    return true;
}

void ViewBokeh::destroy_pair(Pair& t) {
    if (t.fb) vkDestroyFramebuffer(ctx_.device, t.fb, nullptr);
    t.fb = VK_NULL_HANDLE;
    vk::destroy_image(ctx_, t.c);
    vk::destroy_image(ctx_, t.a);
}

void ViewBokeh::destroy_target(Target& t) {
    if (t.fb) vkDestroyFramebuffer(ctx_.device, t.fb, nullptr);
    t.fb = VK_NULL_HANDLE;
    vk::destroy_image(ctx_, t.image);
}

void ViewBokeh::destroy_dynamic() {
    destroy_layers();
    for (Pair* q : {&back_[0], &back_[1], &front_[0], &front_[1]}) destroy_pair(*q);
    destroy_target(prep_target_);
    sum_w_ = sum_h_ = 0;
}

void ViewBokeh::destroy_layers() {
    for (Layer& l : layers_) {
        for (Target& t : l.chain) destroy_target(t);
        destroy_pair(l.conv);
    }
    layers_.clear();
    if (out_fb_) vkDestroyFramebuffer(ctx_.device, out_fb_, nullptr);
    out_fb_ = VK_NULL_HANDLE;
    vk::destroy_image(ctx_, depth_);
    vk::destroy_image(ctx_, kernels_);
    if (pool_) vkDestroyDescriptorPool(ctx_.device, pool_, nullptr);
    pool_ = VK_NULL_HANDLE;
    norm_set_ = prep_set_ = VK_NULL_HANDLE;
    built_ = false;
}

VkDescriptorSet ViewBokeh::make_set(const VkImageView (&views)[6], std::string& error) {
    VkDescriptorSet set = VK_NULL_HANDLE;
    VkDescriptorSetAllocateInfo dsai{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO};
    dsai.descriptorPool = pool_;
    dsai.descriptorSetCount = 1;
    dsai.pSetLayouts = &set_layout_;
    if (vkAllocateDescriptorSets(ctx_.device, &dsai, &set) != VK_SUCCESS) {
        error = "bokeh set";
        return VK_NULL_HANDLE;
    }
    VkDescriptorImageInfo info[6];
    VkWriteDescriptorSet w[6]{};
    for (uint32_t i = 0; i < 6; ++i) {
        info[i] = {sampler_, views[i] ? views[i] : kernels_.view, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
        w[i] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET};
        w[i].dstSet = set;
        w[i].dstBinding = i;
        w[i].descriptorCount = 1;
        w[i].descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
        w[i].pImageInfo = &info[i];
    }
    vkUpdateDescriptorSets(ctx_.device, 6, w, 0, nullptr);
    return set;
}

bool ViewBokeh::prepare(uint32_t width, uint32_t height, float um_per_px, const ViewBokehParams& p, VkImageView scene,
                        VkImageView out, std::string& error) {
    if (failed_ && p.generation == failed_generation_ && width == failed_w_ && height == failed_h_) {
        active_ = false;
        return true;
    }
    std::string why;
    if (prepare_impl(width, height, um_per_px, p, scene, out, why)) {
        failed_ = false;
        return true;
    }
    // The viewfinder continues without bokeh; no new attempt until the values or the size change
    __android_log_print(ANDROID_LOG_WARN, "nlg.bokeh", "Viewfinder bokeh off: %s", why.c_str());
    destroy_dynamic();
    active_ = false;
    failed_ = true;
    failed_generation_ = p.generation;
    failed_w_ = width;
    failed_h_ = height;
    (void)error;
    return true;
}

bool ViewBokeh::prepare_impl(uint32_t width, uint32_t height, float um_per_px, const ViewBokehParams& p,
                             VkImageView scene, VkImageView out, std::string& error) {
    if (!p.on || p.depth.empty() || p.depth_w <= 0 || p.depth_h <= 0) {
        active_ = false;
        return true;
    }
    const bool same_target = built_ && width == width_ && height == height_ && um_per_px == um_;
    // New prepass (e.g. after rebaking the film): only reset the references to scene light and target
    if (same_target && (scene != scene_ || out != out_) && !bind_views(scene, out, error)) return false;
    if (same_target && p.generation == generation_) return true;
    generation_ = p.generation;

    // Focus depth: median in the window around the focus point (like develop::depth_for_scene)
    const int dw = p.depth_w, dh = p.depth_h;
    const int fx = std::clamp(int(p.focus_u * float(dw)), 0, dw - 1), fy = std::clamp(int(p.focus_v * float(dh)), 0, dh - 1);
    const int rx = std::max(1, dw / 40), ry = std::max(1, dh / 40);
    std::vector<float> win;
    for (int y = std::max(0, fy - ry); y <= std::min(dh - 1, fy + ry); ++y)
        for (int x = std::max(0, fx - rx); x <= std::min(dw - 1, fx + rx); ++x) win.push_back(p.depth[size_t(y) * dw + x]);
    std::nth_element(win.begin(), win.begin() + long(win.size() / 2), win.end());
    focus_ = win[win.size() / 2];
    const auto [mn, mx] = std::minmax_element(p.depth.begin(), p.depth.end());
    // Blur circle linear in depth and in the image-side focus position (develop::signed_coc_px), in output pixels:
    // k per depth unit, per_um per µm of focus position (longitudinal chromatic aberration per channel)
    k_ = develop::signed_coc_px(focus_ + 1.0f, focus_, p.focal_mm, p.f_number, p.near_m, um_per_px, 0.0f);
    const float per_um = develop::signed_coc_px(focus_, focus_, p.focal_mm, p.f_number, p.near_m, um_per_px, 1.0f);
    // like apply_bokeh: longitudinal CA red +, blue −
    const float delta[3] = {p.lca_um * per_um, 0.0f, -p.lca_um * per_um};
    // Half lens: in the near half the focus is closer; the blur circle shifts there by −k · offset.
    // The direction applies in the upright photo and is rotated into the position of the screen (n_s · q = n · upright(q)).
    {
        const float ang = p.split_angle_deg * 3.14159265f / 180.0f, width = std::max(p.split_width, 0.01f);
        float nx = std::cos(ang), ny = std::sin(ang);
        switch (p.orientation) {
            case 3: nx = -nx; ny = -ny; break;
            case 6: { const float t = nx; nx = ny; ny = -t; break; }
            case 8: { const float t = nx; nx = -ny; ny = t; break; }
            default: break;
        }
        split_[0] = nx / width;
        split_[1] = ny / width;
        split_[2] = p.split_pos / width;
        split_[3] = -k_ * p.split_diopter * p.near_m;
        band_ = std::max(p.split_band, 0.0f) / width;
    }
    const float reach = std::max(std::fabs(k_ * (*mn - focus_)), std::fabs(k_ * (*mx - focus_))) +
                        std::fabs(delta[0]) + std::fabs(split_[3]);
    if (reach < kSharpPx) {  // nothing visibly blurred
        active_ = false;
        return true;
    }
    // Reach in steps of 25% with hysteresis: layers and kernels stay as long as it fits; then only the
    // depth is reloaded (no rebuild at every estimate)
    float range = reach_;
    if (range <= 0.0f || reach > range || reach < 0.6f * range)
        range = kSharpPx * std::pow(1.25f, std::ceil(std::log(reach / kSharpPx) / std::log(1.25f)));
    const float lens[kLensValues] = {float(p.blades), p.roundness, p.ring, p.soft, p.spherical, p.lca_um,
                                     p.blade_curvature, p.squeeze, p.apodization, p.onion_amount,
                                     p.onion_rings, float(p.mask), p.mask_a, p.mask_b, p.mask_angle_deg,
                                     p.split_diopter, p.split_angle_deg, p.split_pos, p.split_width, float(p.orientation),
                                     p.rotation_deg, p.blade_skew, p.ring_power, p.core_amount, p.skew, p.skew_angle_deg,
                                     p.spherical_chroma, p.split_band, p.mask_c,
                                     // the longitudinal CA offset (delta) depends on these and is baked into the kernels
                                     p.lca_um != 0.0f ? p.f_number : 0.0f, p.lca_um != 0.0f ? p.focal_mm : 0.0f};
    const bool same_lens = std::equal(lens, lens + kLensValues, lens_);
    if (same_target && range == reach_ && same_lens && depth_.width == uint32_t(dw) && depth_.height == uint32_t(dh)) {
        // Only the depth anew: into the staging buffer; copying happens in record() in the command buffer of the image.
        // So prepare does not wait for the GPU (upload_image waits for the GPU)
        if (!ensure_staging(ctx_, depth_staging_, p.depth.size() * 2, error)) return false;
        auto* dst = static_cast<uint16_t*>(depth_staging_.mapped);
        for (size_t i = 0; i < p.depth.size(); ++i) dst[i] = float_to_half(p.depth[i]);
        depth_dirty_ = true;
        staged_ = true;
        active_ = true;
        return true;
    }

    if (!create_static(error)) return false;
    __android_log_print(ANDROID_LOG_INFO, "nlg.bokeh", "Layers renewed: range %.1f px, %ux%u", range, width, height);
    destroy_layers();
    depth_dirty_ = kernels_dirty_ = false;
    staged_ = kernels_staged_ = false;
    active_ = false;
    width_ = width;
    height_ = height;
    um_ = um_per_px;
    reach_ = range;
    std::copy(lens, lens + kLensValues, lens_);
    // Fixed layers at equal spacing, one exactly in the focal plane (sharp at full resolution)
    step_ = range / float(kSideLayers);
    first_ = -float(kSideLayers) * step_;
    develop::BokehOptions o;
    o.blades = p.blades;
    o.roundness = p.roundness;
    o.ring = p.ring;
    o.soft = p.soft;
    o.spherical = p.spherical;
    o.blade_curvature = p.blade_curvature;
    o.squeeze = p.squeeze;
    o.apodization = p.apodization;
    o.onion_amount = p.onion_amount;
    o.onion_rings = p.onion_rings;
    o.mask = develop::BokehMask(std::clamp(p.mask, 0, develop::kBokehMaskCount - 1));
    o.rotation_deg = p.rotation_deg;
    o.blade_skew = p.blade_skew;
    o.ring_power = p.ring_power;
    o.core_amount = p.core_amount;
    o.skew = p.skew;
    o.skew_angle_deg = p.skew_angle_deg;
    o.spherical_chroma = p.spherical_chroma;
    o.mask_c = p.mask_c;
    o.mask_a = p.mask_a;
    o.mask_b = p.mask_b;
    o.mask_angle_deg = p.mask_angle_deg;
    o.orientation = p.orientation;  // shape upright in the photo, even if the phone is held sideways
    // Kernels per layer and channel: radius of the channel = layer + offset from the longitudinal CA
    std::vector<std::vector<float>> kernels;  // [layer · 3 + channel]
    std::vector<int> sizes;
    for (int i = -kSideLayers; i <= kSideLayers; ++i) {
        Layer l;
        l.centre = float(i) * step_;
        const float r = std::max({std::fabs(l.centre + delta[0]), std::fabs(l.centre), std::fabs(l.centre + delta[2])});
        l.sharp = std::fabs(l.centre) < kSharpPx;
        if (!l.sharp) {
            // Factor 4 · 2^k, so that the kernel radius in the reduced grid is at most kMaxKernel; size by
            // repeated halving (like the chain)
            l.factor = uint32_t(kMinFactor);
            l.w = std::max(1u, (width + kMinFactor - 1) / kMinFactor);
            l.h = std::max(1u, (height + kMinFactor - 1) / kMinFactor);
            while (r / float(l.factor) > float(kMaxKernel) && l.w > 1 && l.h > 1) {
                l.factor *= 2;
                l.w = (l.w + 1) / 2;
                l.h = (l.h + 1) / 2;
            }
        }
        for (int c = 0; c < 3; ++c) {
            int size = 1;
            kernels.push_back(l.sharp ? std::vector<float>{1.0f}
                                      : develop::bokeh_kernel((l.centre + delta[c]) / float(l.factor), o, size, c));
            sizes.push_back(size);
            l.ksize = std::max(l.ksize, size);
        }
        layers_.push_back(std::move(l));
    }
    cell_ = *std::max_element(sizes.begin(), sizes.end());
    // Kernels in an RGBA16F table (rgb = kernel of red, green, blue, so vfbokeh_conv reads one texel for all three
    // channels): column layer · cell + j, row i, each kernel centered in its cell
    const int n = int(layers_.size());
    const size_t row = size_t(cell_) * n;
    std::vector<uint16_t> atlas(row * size_t(cell_) * 4, float_to_half(0.0f));
    for (int l = 0; l < n; ++l)
        for (int c = 0; c < 3; ++c) {
            const int k = l * 3 + c, sz = sizes[size_t(k)], off = (cell_ - sz) / 2;
            for (int y = 0; y < sz; ++y)
                for (int x = 0; x < sz; ++x)
                    atlas[(size_t(y + off) * row + size_t(l * cell_ + x + off)) * 4 + size_t(c)] =
                        float_to_half(kernels[size_t(k)][size_t(y) * sz + x]);
        }
    // Kernels and depth into host buffers; record() copies them in the frame's command buffer, so a rebuild
    // does not wait for the GPU (VF-08)
    const VkImageUsageFlags upload = VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT;
    if (!vk::create_image(ctx_, vk::ImageKind::Tex2D, kFormat, uint32_t(cell_ * n), uint32_t(cell_), 1, upload, kernels_,
                          error) ||
        !vk::create_image(ctx_, vk::ImageKind::Tex2D, VK_FORMAT_R16_SFLOAT, uint32_t(dw), uint32_t(dh), 1, upload, depth_,
                          error) ||
        !ensure_staging(ctx_, kernel_staging_, atlas.size() * 2, error) ||
        !ensure_staging(ctx_, depth_staging_, p.depth.size() * 2, error))
        return false;
    std::memcpy(kernel_staging_.mapped, atlas.data(), atlas.size() * 2);
    auto* staged_depth = static_cast<uint16_t*>(depth_staging_.mapped);
    for (size_t i = 0; i < p.depth.size(); ++i) staged_depth[i] = float_to_half(p.depth[i]);
    kernels_dirty_ = kernels_staged_ = depth_dirty_ = staged_ = true;

    uint32_t sets = 3 * uint32_t(n) + 2;
    for (const Layer& l : layers_)
        for (uint32_t f = l.factor; f > uint32_t(kMinFactor); f /= 2) ++sets;
    VkDescriptorPoolSize ps{VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 6 * sets};
    VkDescriptorPoolCreateInfo dpci{VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO};
    dpci.flags = VK_DESCRIPTOR_POOL_CREATE_FREE_DESCRIPTOR_SET_BIT;  // bind_views replaces individual sets
    dpci.maxSets = sets;
    dpci.poolSizeCount = 1;
    dpci.pPoolSizes = &ps;
    if (vkCreateDescriptorPool(ctx_.device, &dpci, nullptr, &pool_) != VK_SUCCESS) return error = "bokeh pool", false;
    // Sums at ¼ resolution; sharp layers (contiguous around the focal plane) only in the last pass. They depend only on
    // the output size and stay while it is unchanged.
    const uint32_t sw = std::max(1u, (width + kMinFactor - 1) / kMinFactor);
    const uint32_t sh = std::max(1u, (height + kMinFactor - 1) / kMinFactor);
    if (sw != sum_w_ || sh != sum_h_ || !prep_target_.fb) {
        for (Pair* q : {&back_[0], &back_[1], &front_[0], &front_[1]}) destroy_pair(*q);
        destroy_target(prep_target_);
        sum_w_ = sum_h_ = 0;
        for (Pair* q : {&back_[0], &back_[1], &front_[0], &front_[1]})
            if (!make_pair(*q, sw, sh, error)) return false;
        if (!make_target(prep_target_, sw, sh, error)) return false;
        sum_w_ = sw;
        sum_h_ = sh;
    }
    sharp0_ = n;
    sharp1_ = -1;
    back_n_ = front_n_ = 0;
    for (int i = 0; i < n; ++i) {
        Layer& l = layers_[size_t(i)];
        if (l.sharp) {
            sharp0_ = std::min(sharp0_, i);
            sharp1_ = std::max(sharp1_, i);
            continue;
        }
        uint32_t cw = sum_w_, ch = sum_h_;
        for (uint32_t f = uint32_t(kMinFactor);; f *= 2) {
            l.chain.emplace_back();
            if (!make_target(l.chain.back(), cw, ch, error)) return false;
            if (f >= l.factor) break;
            cw = (cw + 1) / 2;
            ch = (ch + 1) / 2;
        }
        for (size_t j = 0; j + 1 < l.chain.size(); ++j)
            l.down_sets.push_back(make_set({l.chain[j].image.view, nullptr, nullptr, nullptr, nullptr, nullptr}, error));
        if (!make_pair(l.conv, l.w, l.h, error)) return false;
        l.layer_set = make_set({prep_target_.image.view, nullptr, nullptr, nullptr, nullptr, nullptr}, error);
        l.conv_set = make_set({l.chain.back().image.view, kernels_.view, nullptr, nullptr, nullptr, nullptr}, error);
        // k-th layer of its sum writes sum[k % 2] and reads the other
        Pair* sum = l.centre < 0.0f ? back_ : front_;
        int& k = l.centre < 0.0f ? back_n_ : front_n_;
        l.sum = &sum[k % 2];
        l.first = k == 0;
        const Pair& prev = sum[(k + 1) % 2];
        l.comp_set = make_set({l.conv.c.view, l.conv.a.view, prev.c.view, prev.a.view, nullptr, nullptr}, error);
        ++k;
        if (!l.layer_set || !l.conv_set || !l.comp_set) return false;
    }
    if (sharp1_ < 0) sharp0_ = sharp1_ = kSideLayers;  // no sharp layer: the middle one counts as sharp
    scene_ = out_ = VK_NULL_HANDLE;
    if (!bind_views(scene, out, error)) return false;
    built_ = true;
    active_ = true;
    return true;
}

bool ViewBokeh::bind_views(VkImageView scene, VkImageView out, std::string& error) {
    if (prep_set_) vkFreeDescriptorSets(ctx_.device, pool_, 1, &prep_set_);
    if (norm_set_) vkFreeDescriptorSets(ctx_.device, pool_, 1, &norm_set_);
    prep_set_ = norm_set_ = VK_NULL_HANDLE;
    if (out_fb_) vkDestroyFramebuffer(ctx_.device, out_fb_, nullptr);
    out_fb_ = VK_NULL_HANDLE;
    scene_ = out_ = VK_NULL_HANDLE;  // set only on success, so a failed bind is repeated
    if (!make_framebuffer(ctx_, rp_, out, width_, height_, out_fb_)) return error = "bokeh out framebuffer", false;
    const Pair& back = back_[(std::max(back_n_, 1) - 1) % 2];
    const Pair& front = front_[(std::max(front_n_, 1) - 1) % 2];
    prep_set_ = make_set({scene, depth_.view, nullptr, nullptr, nullptr, nullptr}, error);
    norm_set_ = make_set({back.c.view, back.a.view, front.c.view, front.a.view, scene, depth_.view}, error);
    if (!prep_set_ || !norm_set_) return false;
    scene_ = scene;
    out_ = out;
    return true;
}

void ViewBokeh::draw(VkCommandBuffer cmd, VkRenderPass rp, VkFramebuffer fb, uint32_t w, uint32_t h, VkPipeline pipe,
                     VkDescriptorSet set, const float push[24]) {
    begin_pass(cmd, rp, fb, w, h);
    vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipe);
    vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, layout_, 0, 1, &set, 0, nullptr);
    vkCmdPushConstants(cmd, layout_, kStages, 0, kPush, push);
    vkCmdDraw(cmd, 3, 1, 0, 0);
    vkCmdEndRenderPass(cmd);
}

bool ViewBokeh::record(VkCommandBuffer cmd, const float push[8], std::string& error) {
    (void)error;
    if (!active_) return true;
    const float last = float(layers_.size() - 1);
    // New kernels and depth from the staging buffers (before all passes, outside a render pass)
    if (kernels_dirty_) {
        copy_to_image(cmd, kernel_staging_, kernels_);
        kernels_dirty_ = false;
    }
    if (depth_dirty_) {
        copy_to_image(cmd, depth_staging_, depth_);
        depth_dirty_ = false;
    }
    // Scene light and position in the layers once at ¼
    {
        const float pp[24] = {push[0], push[1], push[2], last, push[4], push[5], push[6], band_,
                              k_, focus_, first_, step_, 0.0f, float(kMinFactor), 0.0f, float(cell_),
                              0.0f, 0.0f, float(kMinFactor), 0.0f, split_[0], split_[1], split_[2], split_[3]};
        draw(cmd, rp_, prep_target_.fb, sum_w_, sum_h_, prep_, prep_set_, pp);
    }
    // From back (negative blur circle) to front into the two sums
    for (size_t i = 0; i < layers_.size(); ++i) {
        const Layer& l = layers_[i];
        if (l.sharp) continue;
        const float pc[24] = {push[0], push[1], push[2], last, push[4], push[5], push[6], band_,
                              k_, focus_, first_, step_,
                              float(i), float(l.factor), 0.0f, float(cell_),
                              float(l.ksize), l.first ? 1.0f : 0.0f, float(kMinFactor), 0.0f,
                              split_[0], split_[1], split_[2], split_[3]};
        // layer at ¼ (from vfbokeh_prep), then halve down to the factor of the layer; p4 sets the factor (layer.y) to ¼, the grid of this first step
        float p4[24];
        std::copy(pc, pc + 24, p4);
        p4[13] = float(kMinFactor);
        draw(cmd, rp_, l.chain[0].fb, sum_w_, sum_h_, layer_, l.layer_set, p4);
        for (size_t j = 1; j < l.chain.size(); ++j)
            draw(cmd, rp_, l.chain[j].fb, l.chain[j].image.width, l.chain[j].image.height, down_, l.down_sets[j - 1], pc);
        draw(cmd, rp2_, l.conv.fb, l.w, l.h, conv_, l.conv_set, pc);
        draw(cmd, rp2_, l.sum->fb, sum_w_, sum_h_, comp_, l.comp_set, pc);
    }
    // Fully resolved: back, sharp plane from the scene light, front (over per channel), divided by the share
    const float pn[24] = {push[0], push[1], push[2], last, push[4], push[5], push[6], band_,
                          k_, focus_, first_, step_,
                          float(sharp0_), float(sharp1_), back_n_ > 0 ? 1.0f : 0.0f, front_n_ > 0 ? 1.0f : 0.0f,
                          0.0f, 0.0f, float(kMinFactor), 0.0f, split_[0], split_[1], split_[2], split_[3]};
    draw(cmd, rp_, out_fb_, width_, height_, norm_, norm_set_, pn);
    return true;
}

}  // namespace nlg::preview
