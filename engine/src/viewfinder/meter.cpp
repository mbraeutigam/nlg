#include "viewfinder/meter.h"

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <vector>

#include "develop/raw.h"
#include "detect_frag.h"      // generated from shaders/detect.frag (image for the depth estimation)
#include "meter_frag.h"       // generated from shaders/meter.frag
#include "film/passes.h"
#include "film/tables.h"  // half_to_float
#include "viewfinder_vert.h"  // generated from shaders/viewfinder.vert

namespace nlg::viewfinder {

namespace {
constexpr VkShaderStageFlags kStages = VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT;
}  // namespace

FrameMeter::~FrameMeter() {
    if (!ctx_.device) return;
    destroy(meter_);
    destroy(detect_);
    if (vert_) vkDestroyShaderModule(ctx_.device, vert_, nullptr);
}

void FrameMeter::forget(Pass& pass) {
    for (auto& [l, p] : pass.pipes) {
        if (p.pipeline) vkDestroyPipeline(ctx_.device, p.pipeline, nullptr);
        if (p.layout) vkDestroyPipelineLayout(ctx_.device, p.layout, nullptr);
    }
    pass.pipes.clear();
}

void FrameMeter::forget_layouts() {
    forget(meter_);
    forget(detect_);
}

void FrameMeter::destroy(Pass& pass) {
    forget(pass);
    if (pass.fb) vkDestroyFramebuffer(ctx_.device, pass.fb, nullptr);
    vk::destroy_image(ctx_, pass.target);
    vk::destroy_buffer(ctx_, pass.readback);
    if (pass.rp) vkDestroyRenderPass(ctx_.device, pass.rp, nullptr);
    if (pass.frag) vkDestroyShaderModule(ctx_.device, pass.frag, nullptr);
    pass = Pass{};
}

bool FrameMeter::ensure(Pass& pass, int w, int h, std::string& error) {
    if (!vert_ && !preview::make_module(ctx_, shader_viewfinder_vert, shader_viewfinder_vert_size, vert_, error)) return false;
    if (!pass.frag) {
        const bool is_meter = &pass == &meter_;
        pass.format = is_meter ? VK_FORMAT_R16G16B16A16_SFLOAT : VK_FORMAT_R8G8B8A8_UNORM;
        pass.bytes_per_px = is_meter ? 8 : 4;
        if (!(is_meter ? preview::make_module(ctx_, shader_meter_frag, shader_meter_frag_size, pass.frag, error)
                       : preview::make_module(ctx_, shader_detect_frag, shader_detect_frag_size, pass.frag, error)) ||
            !preview::make_color_pass(ctx_, pass.format, pass.rp, error))
            return false;
    }
    if (w == pass.w && h == pass.h && pass.target.image) return true;
    if (pass.fb) vkDestroyFramebuffer(ctx_.device, pass.fb, nullptr);
    pass.fb = VK_NULL_HANDLE;
    vk::destroy_image(ctx_, pass.target);
    vk::destroy_buffer(ctx_, pass.readback);
    pass.pending = false;
    pass.w = w;
    pass.h = h;
    const VkImageUsageFlags usage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
    if (!vk::create_image(ctx_, vk::ImageKind::Tex2D, pass.format, uint32_t(w), uint32_t(h), 1, usage, pass.target, error) ||
        !vk::create_host_buffer(ctx_, VkDeviceSize(w) * h * pass.bytes_per_px, VK_BUFFER_USAGE_TRANSFER_DST_BIT,
                                pass.readback, error, /*readback=*/true))
        return false;
    if (!preview::make_framebuffer(ctx_, pass.rp, pass.target.view, uint32_t(w), uint32_t(h), pass.fb))
        return error = "meter framebuffer", false;
    return true;
}

const FrameMeter::Pipe* FrameMeter::pipe(Pass& pass, VkDescriptorSetLayout set0_layout, std::string& error) {
    Pipe& p = pass.pipes[set0_layout];
    if (!p.pipeline) {
        VkPushConstantRange pcr{kStages, 0, 48};
        VkPipelineLayoutCreateInfo plci{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};
        plci.setLayoutCount = 1;
        plci.pSetLayouts = &set0_layout;
        plci.pushConstantRangeCount = 1;
        plci.pPushConstantRanges = &pcr;
        if (!p.layout && vkCreatePipelineLayout(ctx_.device, &plci, nullptr, &p.layout) != VK_SUCCESS) {
            p.layout = VK_NULL_HANDLE;
            return error = "meter layout", nullptr;
        }
        if (!preview::make_fullscreen_pipeline(ctx_, vert_, pass.frag, pass.rp, p.layout, p.pipeline, error)) return nullptr;
    }
    return &p;
}

void FrameMeter::draw(Pass& pass, const Pipe& p, VkCommandBuffer cmd, VkDescriptorSet set0, const float push[12]) {
    preview::begin_pass(cmd, pass.rp, pass.fb, uint32_t(pass.w), uint32_t(pass.h));
    vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, p.pipeline);
    vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, p.layout, 0, 1, &set0, 0, nullptr);
    vkCmdPushConstants(cmd, p.layout, kStages, 0, 48, push);
    vkCmdDraw(cmd, 3, 1, 0, 0);
    vkCmdEndRenderPass(cmd);
    VkImageMemoryBarrier toCopy{VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER};
    toCopy.srcAccessMask = VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
    toCopy.dstAccessMask = VK_ACCESS_TRANSFER_READ_BIT;
    toCopy.oldLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
    toCopy.newLayout = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
    toCopy.srcQueueFamilyIndex = toCopy.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    toCopy.image = pass.target.image;
    toCopy.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
    vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, 0, nullptr,
                         0, nullptr, 1, &toCopy);
    VkBufferImageCopy region{};
    region.imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
    region.imageExtent = {uint32_t(pass.w), uint32_t(pass.h), 1};
    vkCmdCopyImageToBuffer(cmd, pass.target.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, pass.readback.buffer, 1, &region);
    VkBufferMemoryBarrier host{VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER};
    host.srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
    host.dstAccessMask = VK_ACCESS_HOST_READ_BIT;
    host.srcQueueFamilyIndex = host.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    host.buffer = pass.readback.buffer;
    host.size = VK_WHOLE_SIZE;
    vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_HOST_BIT, 0, 0, nullptr, 1, &host, 0,
                         nullptr);
    pass.pending = true;
}

bool FrameMeter::record(VkCommandBuffer cmd, VkDescriptorSetLayout set0_layout, VkDescriptorSet set0, int buffer_w,
                        int buffer_h, std::string& error, bool detect) {
    if (buffer_w <= 0 || buffer_h <= 0) return true;
    // Grid size like develop::luma_grid (whole buffer: the viewfinder is already the zoom crop)
    const int gw = std::min(develop::VIEW_GRID, buffer_w);
    const int gh = std::clamp(int(std::lround(double(gw) * buffer_h / buffer_w)), 1, buffer_h);
    // All or nothing: create every resource before the first command. After an error the caller destroys the meter,
    // and cmd is submitted anyway, so it must not refer to any of its objects.
    const Pipe* mp = ensure(meter_, gw, gh, error) ? pipe(meter_, set0_layout, error) : nullptr;
    if (!mp) return false;
    const Pipe* dp = nullptr;
    if (detect) {  // image for detection in the orientation of the buffer, long side kDetectSize
        const double s = double(kDetectSize) / std::max(buffer_w, buffer_h);
        const int dw = std::max(1, int(std::lround(buffer_w * s))), dh = std::max(1, int(std::lround(buffer_h * s)));
        dp = ensure(detect_, dw, dh, error) ? pipe(detect_, set0_layout, error) : nullptr;
        if (!dp) return false;
    }
    // uv = st (buffer without rotation), cell center per pixel of the grid
    const float push[12] = {1, 0, 0, 0, 0, 1, 0, 0, 1.0f / float(gw), 1.0f / float(gh), 0, 0};
    draw(meter_, *mp, cmd, set0, push);
    if (dp) {  // cell = one pixel of the detect image: 4 × 4 box over its footprint (VF-05)
        const float pd[12] = {1, 0, 0, 0, 0, 1, 0, 0, 1.0f / float(detect_.w), 1.0f / float(detect_.h), 0, 0};
        draw(detect_, *dp, cmd, set0, pd);
    }
    return true;
}

double FrameMeter::read() {
    if (detect_.pending && detect_.readback.mapped) {
        detect_.pending = false;
        vk::invalidate_for_host(ctx_, detect_.readback);
        const auto* px = static_cast<const uint8_t*>(detect_.readback.mapped);
        detect_rgb_.resize(size_t(detect_.w) * detect_.h * 3);
        for (size_t i = 0, n = size_t(detect_.w) * detect_.h; i < n; ++i)
            std::memcpy(&detect_rgb_[i * 3], px + i * 4, 3);
        detect_ready_ = true;
    }
    if (!meter_.pending || !meter_.readback.mapped) return 0.0;
    meter_.pending = false;
    vk::invalidate_for_host(ctx_, meter_.readback);
    const auto* px = static_cast<const uint16_t*>(meter_.readback.mapped);
    grid_w_ = meter_.w;
    grid_h_ = meter_.h;
    grid_.resize(size_t(grid_w_) * grid_h_);
    rgb_grid_.resize(grid_.size() * 3);
    for (size_t i = 0; i < grid_.size(); ++i) {
        const float v = preview::half_to_float(px[i * 4]);
        grid_[i] = std::isfinite(v) ? std::max(v, 0.0f) : 0.0f;
        for (int c = 0; c < 3; ++c) rgb_grid_[i * 3 + c] = preview::half_to_float(px[i * 4 + 1 + c]);
    }
    return develop::grid_meter(grid_, grid_w_, grid_h_);
}

bool FrameMeter::take_detect(std::vector<uint8_t>& rgb, int& w, int& h) {
    if (!detect_ready_) return false;
    detect_ready_ = false;
    rgb.swap(detect_rgb_);
    w = detect_.w;
    h = detect_.h;
    return true;
}

}  // namespace nlg::viewfinder
