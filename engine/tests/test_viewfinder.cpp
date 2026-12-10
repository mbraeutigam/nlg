// Image geometry of the viewfinder: rotation, mirroring, centered crop.
#include <cmath>
#include <vector>

#include "nlg_test.h"
#include "viewfinder/meter.h"
#include "viewfinder/transform.h"
#include "viewfinder/viewfinder.h"
#include "vk/context.h"
#include "vk/resources.h"

using nlg::viewfinder::apply;
using nlg::viewfinder::fill_transform;
using nlg::viewfinder::Geometry;

namespace {
bool near(std::array<float, 2> p, float u, float v) { return std::fabs(p[0] - u) < 1e-5f && std::fabs(p[1] - v) < 1e-5f; }
}  // namespace

TEST(identity_when_aspect_matches) {
    Geometry g{1920, 1080, 1920, 1080, 0, false};
    auto m = fill_transform(g);
    CHECK(near(apply(m, 0, 0), 0, 0));
    CHECK(near(apply(m, 1, 1), 1, 1));
    CHECK(near(apply(m, 0.5f, 0.5f), 0.5f, 0.5f));
}

TEST(rotation_90_maps_corners) {
    // Landscape buffer, portrait area with matching aspect ratio: no crop.
    Geometry g{1600, 1200, 1200, 1600, 90, false};
    auto m = fill_transform(g);
    // Clockwise rotation: the top left of the display comes from the bottom left of the buffer.
    CHECK(near(apply(m, 0, 0), 0, 1));
    CHECK(near(apply(m, 1, 0), 0, 0));
    CHECK(near(apply(m, 0, 1), 1, 1));
    CHECK(near(apply(m, 1, 1), 1, 0));
}

TEST(rotation_270_and_180) {
    Geometry g{1600, 1200, 1200, 1600, 270, false};
    auto m = fill_transform(g);
    CHECK(near(apply(m, 0, 0), 1, 0));
    CHECK(near(apply(m, 1, 1), 0, 1));
    Geometry h{1600, 1200, 1600, 1200, 180, false};
    auto n = fill_transform(h);
    CHECK(near(apply(n, 0, 0), 1, 1));
    CHECK(near(apply(n, 1, 1), 0, 0));
}

TEST(center_crop_keeps_aspect) {
    // 4:3 buffer (upright 3:4) on a tall portrait area 1080×2400: cropped left and right.
    Geometry g{1440, 1080, 1080, 2400, 90, false};
    auto m = fill_transform(g);
    const auto a = apply(m, 0, 0), b = apply(m, 1, 1);
    // The height of the area shows the full buffer width (u), the width only part of the buffer height (v):
    // visible (1440·1080)/(1080·2400) = 0.6
    CHECK(std::fabs(std::fabs(b[0] - a[0]) - 1.0f) < 1e-5f);
    CHECK(std::fabs(std::fabs(a[1] - b[1]) - 0.6f) < 1e-4f);
    CHECK(near(apply(m, 0.5f, 0.5f), 0.5f, 0.5f));
}

TEST(mirror_flips_horizontally_after_rotation) {
    Geometry g{1600, 1200, 1200, 1600, 270, true};
    auto m = fill_transform(g);
    Geometry plain = g;
    plain.mirror = false;
    auto n = fill_transform(plain);
    CHECK(near(apply(m, 0, 0), apply(n, 1, 0)[0], apply(n, 1, 0)[1]));
}

// VF-02: after VK_ERROR_DEVICE_LOST frame() returns kDeviceLost at once, without Vulkan calls (no surface needed).
TEST(viewfinder_lost_device_fails_fast) {
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    {
        nlg::viewfinder::Viewfinder vf(ctx);
        ctx.lost = true;
        for (int i = 0; i < 3; ++i) {
            std::string e;
            CHECK(!vf.frame(nullptr, 0, e));
            CHECK_MSG(e == nlg::viewfinder::kDeviceLost, e);
        }
        CHECK(vf.stats().last_error == nlg::viewfinder::kDeviceLost);
        CHECK(vf.stats().dropped == 3);
        ctx.lost = false;
    }
    nlg::vk::destroy_context(ctx);
}

// VF-05 (docs/49): the image for the depth estimation is 518 px on the long side and averages 4 × 4 samples per pixel.
// A 1920 × 1440 camera image with fine vertical stripes (period 2 px, much finer than the detect image can show):
// the result must be an even grey (little spread); one bilinear tap per pixel aliased into bands.
TEST(detect_image_is_518_px_and_box_filtered) {
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err), err);
    {
        const uint32_t w = 1920, h = 1440;
        nlg::vk::Image cam;
        CHECK_MSG(nlg::vk::create_image(ctx, nlg::vk::ImageKind::Tex2D, VK_FORMAT_R8G8B8A8_UNORM, w, h, 1,
                                        VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT, cam, err), err);
        std::vector<uint8_t> px(size_t(w) * h * 4, 255);
        for (uint32_t y = 0; y < h; ++y)
            for (uint32_t x = 0; x < w; ++x)
                for (int c = 0; c < 3; ++c) px[(size_t(y) * w + x) * 4 + c] = x % 2 == 0 ? 255 : 0;
        CHECK_MSG(nlg::vk::upload_image(ctx, cam, px.data(), px.size(), err), err);
        VkSamplerCreateInfo sci{VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO};
        sci.magFilter = sci.minFilter = VK_FILTER_LINEAR;
        sci.addressModeU = sci.addressModeV = sci.addressModeW = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
        VkSampler sampler = VK_NULL_HANDLE;
        CHECK(vkCreateSampler(ctx.device, &sci, nullptr, &sampler) == VK_SUCCESS);
        VkDescriptorSetLayoutBinding b{0, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK_SHADER_STAGE_FRAGMENT_BIT,
                                       nullptr};
        VkDescriptorSetLayoutCreateInfo dl{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO};
        dl.bindingCount = 1;
        dl.pBindings = &b;
        VkDescriptorSetLayout layout = VK_NULL_HANDLE;
        CHECK(vkCreateDescriptorSetLayout(ctx.device, &dl, nullptr, &layout) == VK_SUCCESS);
        VkDescriptorPoolSize ps{VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1};
        VkDescriptorPoolCreateInfo dp{VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO};
        dp.maxSets = 1;
        dp.poolSizeCount = 1;
        dp.pPoolSizes = &ps;
        VkDescriptorPool pool = VK_NULL_HANDLE;
        CHECK(vkCreateDescriptorPool(ctx.device, &dp, nullptr, &pool) == VK_SUCCESS);
        VkDescriptorSetAllocateInfo ai{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO};
        ai.descriptorPool = pool;
        ai.descriptorSetCount = 1;
        ai.pSetLayouts = &layout;
        VkDescriptorSet set = VK_NULL_HANDLE;
        CHECK(vkAllocateDescriptorSets(ctx.device, &ai, &set) == VK_SUCCESS);
        VkDescriptorImageInfo ii{sampler, cam.view, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
        VkWriteDescriptorSet wd{VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET};
        wd.dstSet = set;
        wd.descriptorCount = 1;
        wd.descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
        wd.pImageInfo = &ii;
        vkUpdateDescriptorSets(ctx.device, 1, &wd, 0, nullptr);
        {
            nlg::viewfinder::FrameMeter meter(ctx);
            nlg::vk::OneShot job(ctx);
            VkCommandBuffer cmd = job.begin(err);
            CHECK_MSG(cmd != VK_NULL_HANDLE, err);
            CHECK_MSG(meter.record(cmd, layout, set, int(w), int(h), err, true), err);
            CHECK_MSG(job.submit_and_wait(err), err);
            meter.read();
            std::vector<uint8_t> rgb;
            int dw = 0, dh = 0;
            CHECK(meter.take_detect(rgb, dw, dh));
            double mean = 0.0, var = 0.0;
            const size_t n = size_t(dw) * dh;
            for (size_t i = 0; i < n && rgb.size() == n * 3; ++i) mean += rgb[i * 3 + 1] / double(n);
            for (size_t i = 0; i < n && rgb.size() == n * 3; ++i) var += (rgb[i * 3 + 1] - mean) * (rgb[i * 3 + 1] - mean) / n;
            std::printf("    detect image %d × %d: mean %.1f, spread %.1f\n", dw, dh, mean, std::sqrt(var));
            CHECK(dw == 518 && dh == 389);
            CHECK(std::sqrt(var) < 12.0);
        }
        vkDestroyDescriptorPool(ctx.device, pool, nullptr);
        vkDestroyDescriptorSetLayout(ctx.device, layout, nullptr);
        vkDestroySampler(ctx.device, sampler, nullptr);
        nlg::vk::destroy_image(ctx, cam);
    }
    nlg::vk::destroy_context(ctx);
}
