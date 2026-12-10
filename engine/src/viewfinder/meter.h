// Exposure meter of the viewfinder (docs/22 §4): brightness grid of the camera image on the GPU (shaders/meter.frag),
// read back and measured as in the development (develop::grid_meter). The development brings the raw to
// this value, so the photo becomes as bright as the viewfinder.
//
// On request it also draws a small RGB image of the camera image (long side kDetectSize, sensor orientation)
// for the animal detection (docs/30 §4).
#pragma once

#include <vulkan/vulkan.h>

#include <cstdint>
#include <map>
#include <string>
#include <vector>

#include "vk/context.h"
#include "vk/resources.h"

namespace nlg::viewfinder {

class FrameMeter {
public:
    explicit FrameMeter(const vk::Context& ctx) : ctx_(ctx) {}
    ~FrameMeter();
    FrameMeter(const FrameMeter&) = delete;
    FrameMeter& operator=(const FrameMeter&) = delete;

    static constexpr int kDetectSize = 518;  // long side of the image for detection (input size of the depth model)

    // Draw the grid for a camera buffer buffer_w × buffer_h and copy it into the readback buffer (outside
    // a render pass). set0: camera buffer with its sampler. detect: also the image for detection.
    bool record(VkCommandBuffer cmd, VkDescriptorSetLayout set0_layout, VkDescriptorSet set0, int buffer_w, int buffer_h,
                std::string& error, bool detect = false);
    // After waiting for the GPU: meter value of the most recently drawn grid (0 = none). The grid itself is then
    // available in grid(); an image for detection in take_detect().
    double read();
    const std::vector<float>& grid() const { return grid_; }
    // Linear RGB per cell (3 values), size like grid(); for the camera calibration (docs/22 §6.1)
    const std::vector<float>& rgb_grid() const { return rgb_grid_; }
    int grid_w() const { return grid_w_; }
    int grid_h() const { return grid_h_; }
    // RGB, 3 bytes per pixel, sRGB like the camera image; empty = none since the last take_detect
    bool take_detect(std::vector<uint8_t>& rgb, int& w, int& h);
    // Set layouts of the camera became invalid (new formats): discard pipelines.
    void forget_layouts();

private:
    struct Pipe {
        VkPipelineLayout layout = VK_NULL_HANDLE;
        VkPipeline pipeline = VK_NULL_HANDLE;
    };
    // One pass into its own target with readback buffer
    struct Pass {
        VkFormat format = VK_FORMAT_UNDEFINED;
        int bytes_per_px = 0;
        int w = 0, h = 0;
        bool pending = false;
        vk::Image target;
        vk::Buffer readback;
        VkFramebuffer fb = VK_NULL_HANDLE;
        VkRenderPass rp = VK_NULL_HANDLE;
        VkShaderModule frag = VK_NULL_HANDLE;
        std::map<VkDescriptorSetLayout, Pipe> pipes;
    };
    bool ensure(Pass& pass, int w, int h, std::string& error);
    // Pipeline of the pass for the camera set layout (created on first use); nullptr = error
    const Pipe* pipe(Pass& pass, VkDescriptorSetLayout set0_layout, std::string& error);
    void draw(Pass& pass, const Pipe& p, VkCommandBuffer cmd, VkDescriptorSet set0, const float push[12]);
    void destroy(Pass& pass);
    void forget(Pass& pass);

    const vk::Context& ctx_;
    VkShaderModule vert_ = VK_NULL_HANDLE;
    Pass meter_, detect_;
    int grid_w_ = 0, grid_h_ = 0;
    std::vector<float> grid_;
    std::vector<float> rgb_grid_;
    std::vector<uint8_t> detect_rgb_;
    bool detect_ready_ = false;
};

}  // namespace nlg::viewfinder
