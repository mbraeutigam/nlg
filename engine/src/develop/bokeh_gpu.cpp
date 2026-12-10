#include "develop/bokeh_gpu.h"

#include <algorithm>
#include <array>
#include <cmath>
#include <cstring>

#include "util/activity.h"
#include "util/parallel.h"
#include "film/pack.h"  // float_to_half
#include "film/passes.h"
#include "film/tables.h"  // half_to_float
#include "vk/resources.h"
#include "bokeh_comp_comp.h"
#include "bokeh_conv_big_comp.h"
#include "bokeh_conv_comp.h"
#include "bokeh_down_comp.h"
#include "bokeh_fill_comp.h"
#include "bokeh_final_comp.h"
#include "bokeh_gauss_h_comp.h"
#include "bokeh_gauss_v_comp.h"
#include "bokeh_region_comp.h"
#include "bokeh_region_h_comp.h"

namespace nlg::develop {
namespace {

// Push constants, layout like P in bokeh_common.glsl (do not change the order)
struct Push {
    int32_t W, H, x0, y0, x1, y1, f, sw, sh, layer, ch, ksize, gr, plane;
    float rsq;
    int32_t ident;
    int32_t gy;  // first workgroup row of a band
};

enum Kernel { kDown, kRegion, kRegionH, kGaussH, kGaussV, kFill, kConv, kConvBig, kComp, kFinal, kKernels };
constexpr int kBindings = 9;  // buffers 0–8 as in bokeh_common.glsl; buffer 2 (acc) is read back
// Layout of the parameter buffer as in bokeh_common.glsl: kernels from channel · kStride (at most 35 × 35), then the
// Gauss weights of the supplement strip (at most 2 · 32 + 1)
constexpr int kStride = 1280, kGaussAt = 3 * kStride, kParams = 4096;
constexpr int kSmallKernel = 19;  // up to this kernel size bokeh_conv.comp computes, above it bokeh_conv_big.comp

// Viewfinder running (docs/38 §13): GPU jobs of about kBandTargetMs, with priority for the viewfinder in between.
// Short dispatches are batched into one job; a longer dispatch is split into bands of workgroup rows, each band its own
// job. The band height follows the measured GPU time per workgroup. Every invocation computes the same as without
// bands (the shaders add the band offset p.gy to the workgroup row), so the image does not change.
constexpr double kBandTargetMs = 20.0;
constexpr int kBandStartGroups = 8;     // first band of a kernel: 8 workgroup rows (128 invocation rows)
constexpr int64_t kYieldNs = 34'000'000;  // wait at most this long for the next viewfinder image (as in the film pass)

// All Vulkan objects of a call; cleans up in reverse order
struct Gpu {
    const vk::Context& ctx;
    std::array<vk::Buffer, kBindings> buf{};
    VkDescriptorSetLayout set_layout = VK_NULL_HANDLE;
    VkPipelineLayout layout = VK_NULL_HANDLE;
    std::array<VkPipeline, kKernels> pipe{};
    VkDescriptorPool pool = VK_NULL_HANDLE;
    VkDescriptorSet set = VK_NULL_HANDLE;

    explicit Gpu(const vk::Context& c) : ctx(c) {}
    ~Gpu() {
        if (ctx.hung) return;  // the GPU may still use the objects: leak (vk::Context::hung)
        if (pool) vkDestroyDescriptorPool(ctx.device, pool, nullptr);
        for (VkPipeline p : pipe)
            if (p) vkDestroyPipeline(ctx.device, p, nullptr);
        if (layout) vkDestroyPipelineLayout(ctx.device, layout, nullptr);
        if (set_layout) vkDestroyDescriptorSetLayout(ctx.device, set_layout, nullptr);
        for (vk::Buffer& b : buf) vk::destroy_buffer(ctx, b);
    }

    bool init(const std::array<VkDeviceSize, kBindings>& sizes, std::string& error) {
        for (int i = 0; i < kBindings; ++i)
            if (!vk::create_host_buffer(ctx, std::max<VkDeviceSize>(sizes[size_t(i)], 16),
                                        VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT,
                                        buf[size_t(i)], error, /*readback=*/i == 2))
                return false;
        std::array<VkDescriptorSetLayoutBinding, kBindings> bind{};
        for (int i = 0; i < kBindings; ++i)
            bind[size_t(i)] = {uint32_t(i), VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr};
        VkDescriptorSetLayoutCreateInfo dslci{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO};
        dslci.bindingCount = kBindings;
        dslci.pBindings = bind.data();
        if (vkCreateDescriptorSetLayout(ctx.device, &dslci, nullptr, &set_layout) != VK_SUCCESS)
            return error = "Bokeh: descriptor layout", false;
        VkPushConstantRange pcr{VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(Push)};
        VkPipelineLayoutCreateInfo plci{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};
        plci.setLayoutCount = 1;
        plci.pSetLayouts = &set_layout;
        plci.pushConstantRangeCount = 1;
        plci.pPushConstantRanges = &pcr;
        if (vkCreatePipelineLayout(ctx.device, &plci, nullptr, &layout) != VK_SUCCESS)
            return error = "Bokeh: pipeline layout", false;
        const std::array<std::pair<const unsigned char*, size_t>, kKernels> code = {{
            {shader_bokeh_down_comp, shader_bokeh_down_comp_size},
            {shader_bokeh_region_comp, shader_bokeh_region_comp_size},
            {shader_bokeh_region_h_comp, shader_bokeh_region_h_comp_size},
            {shader_bokeh_gauss_h_comp, shader_bokeh_gauss_h_comp_size},
            {shader_bokeh_gauss_v_comp, shader_bokeh_gauss_v_comp_size},
            {shader_bokeh_fill_comp, shader_bokeh_fill_comp_size},
            {shader_bokeh_conv_comp, shader_bokeh_conv_comp_size},
            {shader_bokeh_conv_big_comp, shader_bokeh_conv_big_comp_size},
            {shader_bokeh_comp_comp, shader_bokeh_comp_comp_size},
            {shader_bokeh_final_comp, shader_bokeh_final_comp_size},
        }};
        for (int k = 0; k < kKernels; ++k) {
            VkShaderModule module = VK_NULL_HANDLE;
            if (!preview::make_module(ctx, code[size_t(k)].first, code[size_t(k)].second, module, error))
                return error = "Bokeh: shader module", false;
            VkComputePipelineCreateInfo cpci{VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO};
            cpci.stage.sType = VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO;
            cpci.stage.stage = VK_SHADER_STAGE_COMPUTE_BIT;
            cpci.stage.module = module;
            cpci.stage.pName = "main";
            cpci.layout = layout;
            const VkResult r = vkCreateComputePipelines(ctx.device, ctx.pipeline_cache, 1, &cpci, nullptr, &pipe[size_t(k)]);
            vkDestroyShaderModule(ctx.device, module, nullptr);
            if (r != VK_SUCCESS) return error = "Bokeh: compute pipeline", false;
        }
        VkDescriptorPoolSize ps{VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, kBindings};
        VkDescriptorPoolCreateInfo dpci{VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO};
        dpci.maxSets = 1;
        dpci.poolSizeCount = 1;
        dpci.pPoolSizes = &ps;
        if (vkCreateDescriptorPool(ctx.device, &dpci, nullptr, &pool) != VK_SUCCESS)
            return error = "Bokeh: descriptor pool", false;
        VkDescriptorSetAllocateInfo dsai{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO};
        dsai.descriptorPool = pool;
        dsai.descriptorSetCount = 1;
        dsai.pSetLayouts = &set_layout;
        if (vkAllocateDescriptorSets(ctx.device, &dsai, &set) != VK_SUCCESS) return error = "Bokeh: descriptor set", false;
        std::array<VkDescriptorBufferInfo, kBindings> dbi{};
        std::array<VkWriteDescriptorSet, kBindings> wds{};
        for (int i = 0; i < kBindings; ++i) {
            dbi[size_t(i)] = {buf[size_t(i)].buffer, 0, VK_WHOLE_SIZE};
            wds[size_t(i)] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET};
            wds[size_t(i)].dstSet = set;
            wds[size_t(i)].dstBinding = uint32_t(i);
            wds[size_t(i)].descriptorCount = 1;
            wds[size_t(i)].descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
            wds[size_t(i)].pBufferInfo = &dbi[size_t(i)];
        }
        vkUpdateDescriptorSets(ctx.device, kBindings, wds.data(), 0, nullptr);
        return true;
    }

    void dispatch(VkCommandBuffer cmd, Kernel k, const Push& pc, int nx, int ny) const {
        dispatch_groups(cmd, k, pc, nx, 0, (ny + 15) / 16);
    }

    // Workgroup rows g0 … g1−1 of a dispatch over nx × ny invocations
    void dispatch_groups(VkCommandBuffer cmd, Kernel k, const Push& pc, int nx, int g0, int g1) const {
        Push band = pc;
        band.gy = g0;  // the shaders add it to gl_WorkGroupID.y (wg_y, gid_y in bokeh_common.glsl)
        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipe[size_t(k)]);
        vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(Push), &band);
        vkCmdDispatch(cmd, uint32_t((nx + 15) / 16), uint32_t(g1 - g0), 1);
        VkMemoryBarrier mb{VK_STRUCTURE_TYPE_MEMORY_BARRIER};
        mb.srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
        mb.dstAccessMask = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_HOST_READ_BIT;
        vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                             VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_HOST_BIT, 0, 1, &mb, 0, nullptr, 0,
                             nullptr);
    }
};

// Plan of a layer: rectangle at full resolution, reduction f and grid sw × sh (like render() in bokeh.cpp)
struct LayerPlan {
    int l = 0;
    float sr[3] = {0, 0, 0};
    float radius = 0, rs = 0;
    int f = 1, x0 = 0, y0 = 0, x1 = 0, y1 = 0, sw = 0, sh = 0;
};

}  // namespace

bool render_bokeh_gpu(const vk::Context& ctx, std::vector<float>& xyz, int w, int h, const std::vector<float>& coc,
                      const float (&delta)[3], const BokehOptions& o, std::string& error, bool* out_of_memory) {
    if (out_of_memory) *out_of_memory = false;
    const auto [mn, mx] = std::minmax_element(coc.begin(), coc.end());
    const float lo = *mn, hi = *mx;
    const int count = hi > lo ? std::max(2, o.layers) : 1;
    const size_t n = size_t(w) * h;

    // Position of a pixel in the layers 0 … count−1
    const auto pos_at = [&](size_t i) {
        return count == 1 ? 0.0f
                          : std::clamp((coc[i] - lo) / (hi - lo) * float(count - 1), 0.0f, float(count - 1));
    };
    // Content of a layer l: the pixels that alpha_at gives to it, l = ⌊pos + 0.5⌋ (like the CPU path; docs/49 DEV-06);
    // the plan margin covers the neighbourhood. Per row and layer the horizontal range is remembered. pos itself is written only into the GPU buffer below (docs/49 DEV-08: no
    // second full-size copy)
    std::vector<int> row_x0(size_t(count) * h, w), row_x1(size_t(count) * h, -1);
    parallel_rows(h, [&](int ya, int yb) {
        for (int y = ya; y < yb; ++y)
            for (int x = 0; x < w; ++x) {
                const size_t i = size_t(y) * w + x;
                const float p = pos_at(i);
                const int l = std::min(int(std::floor(p + 0.5f)), count - 1);
                const size_t r = size_t(l) * h + y;
                row_x0[r] = std::min(row_x0[r], x);
                row_x1[r] = std::max(row_x1[r], x);
            }
    });
    struct Box { int x0, y0, x1, y1; };
    std::vector<LayerPlan> plans;
    size_t small_max = 1;
    for (int l = 0; l < count; ++l) {
        Box b{w, h, -1, -1};
        for (int y = 0; y < h; ++y) {
            const size_t r = size_t(l) * h + y;
            if (row_x1[r] < 0) continue;
            b = {std::min(b.x0, row_x0[r]), std::min(b.y0, y), std::max(b.x1, row_x1[r]), y};
        }
        if (b.x1 < 0) continue;
        LayerPlan lp;
        lp.l = l;
        const float centre = count == 1 ? lo : lo + (hi - lo) * float(l) / float(count - 1);
        for (int c = 0; c < 3; ++c) lp.sr[c] = centre + delta[c];
        lp.radius = std::max({std::fabs(lp.sr[0]), std::fabs(lp.sr[1]), std::fabs(lp.sr[2])});
        lp.f = lp.radius < 0.5f ? 1 : std::max(1, int(std::ceil(lp.radius / float(o.max_kernel_px))));
        lp.rs = lp.radius / float(lp.f);
        const int margin = (2 * int(std::ceil(lp.rs)) + int(std::ceil(4.0f * std::max(1.0f, lp.rs / 2.0f))) + 8) * lp.f;
        lp.x0 = std::max(0, (b.x0 - margin) / lp.f * lp.f);
        lp.y0 = std::max(0, (b.y0 - margin) / lp.f * lp.f);
        lp.x1 = std::min(w, b.x1 + 1 + margin);
        lp.y1 = std::min(h, b.y1 + 1 + margin);
        lp.sw = (lp.x1 - lp.x0 + lp.f - 1) / lp.f;
        lp.sh = (lp.y1 - lp.y0 + lp.f - 1) / lp.f;
        if (lp.radius >= 0.5f) small_max = std::max(small_max, size_t(lp.sw) * lp.sh);
        plans.push_back(lp);
    }

    Gpu gpu(ctx);
    const std::array<VkDeviceSize, kBindings> sizes = {n * 8, n * 4, n * 12, small_max * 8, small_max * 4,
                                                        small_max * 4, small_max * 4, small_max * 12, kParams * 4};
    if (!gpu.init(sizes, error)) {
        if (out_of_memory) *out_of_memory = !gpu.buf[size_t(kBindings - 1)].buffer;  // a buffer is missing
        return false;
    }
    {  // upload scene as Float16 and position in the layers (pos)
        auto* im = static_cast<uint32_t*>(gpu.buf[0].mapped);
        parallel_rows(h, [&](int ya, int yb) {
            for (size_t i = size_t(ya) * w; i < size_t(yb) * w; ++i) {
                im[2 * i] = uint32_t(preview::float_to_half(xyz[3 * i])) |
                            (uint32_t(preview::float_to_half(xyz[3 * i + 1])) << 16);
                im[2 * i + 1] = uint32_t(preview::float_to_half(xyz[3 * i + 2]));
            }
        });
        auto* pos = static_cast<float*>(gpu.buf[1].mapped);
        parallel_rows(h, [&](int ya, int yb) {
            for (size_t i = size_t(ya) * w; i < size_t(yb) * w; ++i) pos[i] = pos_at(i);
        });
    }
    vk::OneShot shot(ctx);
    vk::JobLabel label("Bokeh");  // diagnostics (docs/38 §13)
    float* prm = static_cast<float*>(gpu.buf[8].mapped);
    // Viewfinder running: jobs of about kBandTargetMs (see run); otherwise one job per layer. Asked anew per dispatch
    // and job: the viewfinder may start during the bokeh (docs/49 DEV-09)
    uint64_t seen = activity::viewfinder_presents();
    // GPU time per workgroup and unit of work (see weight in run) for each kernel; 0 = not measured yet
    std::array<double, kKernels> ms_per_group{};
    VkCommandBuffer cmd = VK_NULL_HANDLE;
    bool pending = false;     // commands recorded in cmd that are not submitted yet
    double pending_ms = 0.0;  // estimated GPU time of the pending commands
    const auto begin = [&]() {
        cmd = shot.begin(error);
        if (cmd) vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, gpu.layout, 0, 1, &gpu.set, 0, nullptr);
        return cmd != VK_NULL_HANDLE;
    };
    const auto flush = [&]() {
        if (!pending) return true;
        if (activity::viewfinder_active()) activity::yield_to_viewfinder(kYieldNs, seen);
        if (!shot.submit_and_wait(error)) return false;
        pending = false;
        pending_ms = 0.0;
        return begin();
    };
    // Viewfinder running: short dispatches go together into one job up to kBandTargetMs (each job waits for the
    // viewfinder, so many tiny jobs would cost one viewfinder interval each); a longer dispatch goes in bands of
    // workgroup rows, each band its own job. The first dispatch of each kernel is measured in a job of its own.
    const auto run = [&](Kernel k, const Push& pc, int nx, int ny) {
        // Work per workgroup grows with the kernel area (convolution) or the width of the Gauss strip
        const double weight = k == kConv || k == kConvBig ? double(pc.ksize) * pc.ksize
                              : k == kGaussH || k == kGaussV ? double(2 * pc.gr + 1) : 1.0;
        const double gx = std::max(1, (nx + 15) / 16) * weight;
        const int groups = (ny + 15) / 16;
        if (!activity::viewfinder_active()) {
            gpu.dispatch(cmd, k, pc, nx, ny);
            pending = true;
            return true;
        }
        const double per = ms_per_group[size_t(k)];
        const double whole = per * gx * groups;
        if (per > 0.0 && pending_ms + whole <= kBandTargetMs) {  // fits into the pending job
            gpu.dispatch(cmd, k, pc, nx, ny);
            pending = true;
            pending_ms += whole;
            return true;
        }
        for (int g0 = 0; g0 < groups;) {
            const double now = ms_per_group[size_t(k)];
            const int band = now > 0.0 ? std::clamp(int(kBandTargetMs / now / gx), 1, groups) : kBandStartGroups;
            const int g1 = std::min(groups, g0 + band);
            if (!flush()) return false;  // the band starts a job of its own
            gpu.dispatch_groups(cmd, k, pc, nx, g0, g1);
            pending = true;
            if (!flush()) return false;
            const double ms = vk::last_job_gpu_ms() > 0.0 ? vk::last_job_gpu_ms() : vk::last_job_ms();
            if (ms > 0.0) ms_per_group[size_t(k)] = ms / (double(g1 - g0) * gx);
            g0 = g1;
        }
        return true;
    };
    if (!begin()) return false;
    for (size_t li = 0; li <= plans.size(); ++li) {
        Push pc{};
        pc.W = w;
        pc.H = h;
        if (li == 0) {  // set composited color and coverage (acc) to 0
            vkCmdFillBuffer(cmd, gpu.buf[2].buffer, 0, VK_WHOLE_SIZE, 0);
            VkMemoryBarrier mb{VK_STRUCTURE_TYPE_MEMORY_BARRIER};
            mb.srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
            mb.dstAccessMask = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT;
            vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, 1, &mb, 0,
                                 nullptr, 0, nullptr);
            pending = true;
        }
        if (li == plans.size()) {
            if (!run(kFinal, pc, w, h)) return false;
        } else {
            const LayerPlan& lp = plans[li];
            pc.x0 = lp.x0, pc.y0 = lp.y0, pc.x1 = lp.x1, pc.y1 = lp.y1, pc.f = lp.f, pc.sw = lp.sw, pc.sh = lp.sh;
            pc.layer = lp.l;
            int ident = 0;
            for (int c = 0; c < 3; ++c)
                if (std::fabs(lp.sr[c]) < 0.5f) ident |= 1 << c;
            pc.ident = ident;
            if (lp.radius >= 0.5f) {
                // Kernels per channel, padded centered to the common size kmax (rest 0), plus the Gauss weights for the
                // supplement strip
                int ks[3] = {0, 0, 0}, kmax = 1;
                std::vector<float> k[3];
                for (int c = 0; c < 3; ++c)
                    if (!(ident & (1 << c))) {
                        k[c] = bokeh_kernel(lp.sr[c] / float(lp.f), o, ks[c], c);
                        kmax = std::max(kmax, ks[c]);
                    }
                if (kmax * kmax > kStride) return error = "Bokeh: kernel too large for the GPU", false;
                std::fill(prm, prm + kGaussAt, 0.0f);
                for (int c = 0; c < 3; ++c) {
                    const int off = (kmax - ks[c]) / 2;
                    for (int i = 0; i < ks[c]; ++i)
                        for (int j = 0; j < ks[c]; ++j)
                            prm[c * kStride + (i + off) * kmax + (j + off)] = k[c][size_t(i) * ks[c] + j];
                }
                pc.ksize = kmax;
                const float sigma = std::max(1.0f, lp.rs / 2.0f);
                const int gr = int(4.0f * sigma + 0.5f);
                if (kGaussAt + 2 * gr + 1 > kParams) return error = "Bokeh: supplement strip too wide for the GPU", false;
                float sum = 0.0f;
                for (int i = -gr; i <= gr; ++i)
                    sum += (prm[kGaussAt + i + gr] = std::exp(-0.5f * float(i * i) / (sigma * sigma)));
                for (int i = -gr; i <= gr; ++i) prm[kGaussAt + i + gr] /= sum;
                pc.gr = gr;
                pc.rsq = (lp.rs + 1.0f) * (lp.rs + 1.0f);
                if (!run(kDown, pc, lp.sw, lp.sh)) return false;
                // Front-most layer: nothing lies in front of it, so no pixel is filled (docs/49 DEV-07)
                if (li + 1 < plans.size()) {
                    if (!run(kRegion, pc, lp.sw, lp.sh)) return false;
                    if (!run(kRegionH, pc, lp.sw, lp.sh)) return false;
                    for (int plane : {3, 0, 1, 2}) {
                        pc.plane = plane;
                        if (!run(kGaussH, pc, lp.sw, lp.sh)) return false;
                        if (!run(kGaussV, pc, lp.sw, lp.sh)) return false;
                    }
                    if (!run(kFill, pc, lp.sw, lp.sh)) return false;
                }
                // 4 adjacent pixels per thread (bokeh_conv.comp); large kernels: one pixel per thread (bokeh_conv_big.comp)
                const bool small = kmax <= kSmallKernel;
                if (!run(small ? kConv : kConvBig, pc, small ? (lp.sw + 3) / 4 : lp.sw, lp.sh)) return false;
            }
            if (!run(kComp, pc, lp.x1 - lp.x0, lp.y1 - lp.y0)) return false;
        }
        if (!flush()) return false;  // the host writes the parameters of the next layer
    }
    vk::invalidate_for_host(ctx, gpu.buf[2]);
    const auto* res = static_cast<const uint32_t*>(gpu.buf[2].mapped);
    parallel_rows(h, [&](int ya, int yb) {
        for (size_t i = size_t(ya) * w; i < size_t(yb) * w; ++i) {
            const uint32_t a = res[3 * i], b = res[3 * i + 1];
            xyz[3 * i] = preview::half_to_float(uint16_t(a & 0xffff));
            xyz[3 * i + 1] = preview::half_to_float(uint16_t(a >> 16));
            xyz[3 * i + 2] = preview::half_to_float(uint16_t(b & 0xffff));
        }
    });
    return true;
}

}  // namespace nlg::develop
