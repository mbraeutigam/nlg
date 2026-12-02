#include "vk/resources.h"

#include <algorithm>
#include <chrono>
#include <cstring>
#include <vector>

#include "core/diag.h"
#include "util/trace.h"

namespace nlg::vk {

bool create_host_buffer(const Context& ctx, VkDeviceSize size, VkBufferUsageFlags usage, Buffer& out, std::string& error,
                        bool readback) {
    VkBufferCreateInfo bci{VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO};
    bci.size = size;
    bci.usage = usage;
    bci.sharingMode = VK_SHARING_MODE_EXCLUSIVE;
    VkResult r = vkCreateBuffer(ctx.device, &bci, nullptr, &out.buffer);
    if (r != VK_SUCCESS) return out.buffer = VK_NULL_HANDLE, error = "vkCreateBuffer: " + result_string(r), false;
    VkMemoryRequirements req;
    vkGetBufferMemoryRequirements(ctx.device, out.buffer, &req);
    constexpr VkMemoryPropertyFlags kVisible = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT;
    constexpr VkMemoryPropertyFlags kCoherent = VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
    constexpr VkMemoryPropertyFlags kCached = VK_MEMORY_PROPERTY_HOST_CACHED_BIT;
    uint32_t type = UINT32_MAX;
    out.coherent = true;
    if (readback) {  // readback: cached and coherent, otherwise cached (with invalidate)
        type = find_memory_type(ctx, req.memoryTypeBits, kVisible | kCached | kCoherent);
        if (type == UINT32_MAX) {
            type = find_memory_type(ctx, req.memoryTypeBits, kVisible | kCached);
            out.coherent = type == UINT32_MAX;
        }
    }
    if (type == UINT32_MAX) type = find_memory_type(ctx, req.memoryTypeBits, kVisible | kCoherent);
    if (type == UINT32_MAX) return destroy_buffer(ctx, out), error = "no host-visible, coherent memory", false;
    VkMemoryAllocateInfo mai{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};
    mai.allocationSize = req.size;
    mai.memoryTypeIndex = type;
    r = vkAllocateMemory(ctx.device, &mai, nullptr, &out.memory);
    if (r != VK_SUCCESS) {
        out.memory = VK_NULL_HANDLE;
        return destroy_buffer(ctx, out), error = "vkAllocateMemory (buffer): " + result_string(r), false;
    }
    vkBindBufferMemory(ctx.device, out.buffer, out.memory, 0);
    r = vkMapMemory(ctx.device, out.memory, 0, size, 0, &out.mapped);
    if (r != VK_SUCCESS) return out.mapped = nullptr, destroy_buffer(ctx, out), error = "vkMapMemory: " + result_string(r), false;
    out.size = size;
    return true;
}

void invalidate_for_host(const Context& ctx, const Buffer& b) {
    if (b.coherent || !b.memory) return;
    VkMappedMemoryRange range{VK_STRUCTURE_TYPE_MAPPED_MEMORY_RANGE};
    range.memory = b.memory;
    range.offset = 0;
    range.size = VK_WHOLE_SIZE;
    vkInvalidateMappedMemoryRanges(ctx.device, 1, &range);
}

void destroy_buffer(const Context& ctx, Buffer& b) {
    if (ctx.hung) return void(b = Buffer{});  // the GPU may still use it: leak
    if (b.mapped) vkUnmapMemory(ctx.device, b.memory);
    if (b.buffer) vkDestroyBuffer(ctx.device, b.buffer, nullptr);
    if (b.memory) vkFreeMemory(ctx.device, b.memory, nullptr);
    b = Buffer{};
}

bool create_image(const Context& ctx, ImageKind kind, VkFormat format, uint32_t w, uint32_t h, uint32_t d_or_layers,
                  VkImageUsageFlags usage, Image& out, std::string& error) {
    VkImageCreateInfo ici{VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO};
    ici.imageType = kind == ImageKind::Tex3D ? VK_IMAGE_TYPE_3D : VK_IMAGE_TYPE_2D;
    ici.format = format;
    ici.extent = {w, h, kind == ImageKind::Tex3D ? d_or_layers : 1u};
    ici.mipLevels = 1;
    ici.arrayLayers = kind == ImageKind::Tex2DArray ? d_or_layers : 1u;
    ici.samples = VK_SAMPLE_COUNT_1_BIT;
    ici.tiling = VK_IMAGE_TILING_OPTIMAL;
    ici.usage = usage;
    ici.sharingMode = VK_SHARING_MODE_EXCLUSIVE;
    ici.initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;
    VkResult r = vkCreateImage(ctx.device, &ici, nullptr, &out.image);
    if (r != VK_SUCCESS) return out.image = VK_NULL_HANDLE, error = "vkCreateImage: " + result_string(r), false;
    VkMemoryRequirements req;
    vkGetImageMemoryRequirements(ctx.device, out.image, &req);
    const uint32_t type = find_memory_type(ctx, req.memoryTypeBits, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
    if (type == UINT32_MAX) return destroy_image(ctx, out), error = "no device-local memory for image", false;
    VkMemoryAllocateInfo mai{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};
    // Emulator on the Mac (Apple) reports too little memory for 3D images: the image extends into the next allocation
    // and overwrites tables there (NaN in the film, 2026-11-27). There double size, other devices unchanged.
    constexpr uint32_t kVendorApple = 0x106b;
    mai.allocationSize = kind == ImageKind::Tex3D && ctx.vendor_id == kVendorApple ? req.size * 2 : req.size;
    mai.memoryTypeIndex = type;
    r = vkAllocateMemory(ctx.device, &mai, nullptr, &out.memory);
    if (r != VK_SUCCESS) {
        out.memory = VK_NULL_HANDLE;
        return destroy_image(ctx, out), error = "vkAllocateMemory (image): " + result_string(r), false;
    }
    vkBindImageMemory(ctx.device, out.image, out.memory, 0);
    VkImageViewCreateInfo ivci{VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO};
    ivci.image = out.image;
    ivci.viewType = kind == ImageKind::Tex3D ? VK_IMAGE_VIEW_TYPE_3D
                    : kind == ImageKind::Tex2DArray ? VK_IMAGE_VIEW_TYPE_2D_ARRAY : VK_IMAGE_VIEW_TYPE_2D;
    ivci.format = format;
    ivci.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, ici.mipLevels, 0, ici.arrayLayers};
    r = vkCreateImageView(ctx.device, &ivci, nullptr, &out.view);
    if (r != VK_SUCCESS) {
        out.view = VK_NULL_HANDLE;
        return destroy_image(ctx, out), error = "vkCreateImageView: " + result_string(r), false;
    }
    out.format = format;
    out.width = w;
    out.height = h;
    out.depth = ici.extent.depth;
    out.layers = ici.arrayLayers;
    return true;
}

void destroy_image(const Context& ctx, Image& im) {
    if (ctx.hung) return void(im = Image{});  // the GPU may still use it: leak
    if (im.view) vkDestroyImageView(ctx.device, im.view, nullptr);
    if (im.image) vkDestroyImage(ctx.device, im.image, nullptr);
    if (im.memory) vkFreeMemory(ctx.device, im.memory, nullptr);
    im = Image{};
}

OneShot::OneShot(const Context& ctx) : ctx_(ctx) {}

OneShot::~OneShot() {
    if (ctx_.hung) return;  // the GPU may still use the command buffer and the fence: leak
    if (stamps_) vkDestroyQueryPool(ctx_.device, stamps_, nullptr);
    if (fence_) vkDestroyFence(ctx_.device, fence_, nullptr);
    if (pool_) vkDestroyCommandPool(ctx_.device, pool_, nullptr);
}

VkCommandBuffer OneShot::begin(std::string& error) {
    if (ctx_.lost) return error = "Vulkan device lost", nullptr;
    if (!pool_) {
        // pool_ marks the finished setup: fence and command buffer first, so a later begin never uses empty handles
        VkFenceCreateInfo fci{VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
        if (!fence_ && vkCreateFence(ctx_.device, &fci, nullptr, &fence_) != VK_SUCCESS)
            return fence_ = VK_NULL_HANDLE, error = "fence", nullptr;
        VkCommandPoolCreateInfo pci{VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};
        pci.flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;
        pci.queueFamilyIndex = ctx_.queue_family;
        if (vkCreateCommandPool(ctx_.device, &pci, nullptr, &pool_) != VK_SUCCESS)
            return pool_ = VK_NULL_HANDLE, error = "command pool", nullptr;
        VkCommandBufferAllocateInfo cai{VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};
        cai.commandPool = pool_;
        cai.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
        cai.commandBufferCount = 1;
        if (vkAllocateCommandBuffers(ctx_.device, &cai, &cmd_) != VK_SUCCESS) {
            vkDestroyCommandPool(ctx_.device, pool_, nullptr);
            pool_ = VK_NULL_HANDLE;
            cmd_ = VK_NULL_HANDLE;
            return error = "command buffer", nullptr;
        }
        VkPhysicalDeviceProperties props{};
        vkGetPhysicalDeviceProperties(ctx_.physical, &props);
        uint32_t count = 0;
        vkGetPhysicalDeviceQueueFamilyProperties(ctx_.physical, &count, nullptr);
        std::vector<VkQueueFamilyProperties> families(count);
        vkGetPhysicalDeviceQueueFamilyProperties(ctx_.physical, &count, families.data());
        const uint32_t bits = ctx_.queue_family < count ? families[ctx_.queue_family].timestampValidBits : 0;
        if (bits > 0 && props.limits.timestampPeriod > 0.0f) {
            VkQueryPoolCreateInfo qpci{VK_STRUCTURE_TYPE_QUERY_POOL_CREATE_INFO};
            qpci.queryType = VK_QUERY_TYPE_TIMESTAMP;
            qpci.queryCount = 2;
            if (vkCreateQueryPool(ctx_.device, &qpci, nullptr, &stamps_) != VK_SUCCESS) stamps_ = VK_NULL_HANDLE;
            ms_per_tick_ = double(props.limits.timestampPeriod) * 1e-6;
            stamp_mask_ = bits >= 64 ? ~uint64_t(0) : (uint64_t(1) << bits) - 1;
        }
    }
    vkResetCommandBuffer(cmd_, 0);
    VkCommandBufferBeginInfo bi{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
    bi.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
    vkBeginCommandBuffer(cmd_, &bi);
    if (stamps_) {
        vkCmdResetQueryPool(cmd_, stamps_, 0, 2);
        vkCmdWriteTimestamp(cmd_, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, stamps_, 0);
    }
    return cmd_;
}

namespace {
thread_local JobStats t_jobs;
thread_local const char* t_label = "other";
thread_local double t_last_ms = 0.0;
thread_local double t_last_gpu_ms = 0.0;
}  // namespace

double last_job_ms() { return t_last_ms; }
double last_job_gpu_ms() { return t_last_gpu_ms; }

JobStats take_job_stats() {
    const JobStats s = t_jobs;
    t_jobs = JobStats{};
    return s;
}

JobLabel::JobLabel(const char* label) : previous_(t_label) { t_label = label; }
JobLabel::~JobLabel() { t_label = previous_; }

bool OneShot::submit_and_wait(std::string& error) {
    trace::Scope trace("nlg.vk.submit");  // uploads and jobs of the development (docs/38 §13)
    if (stamps_) vkCmdWriteTimestamp(cmd_, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, stamps_, 1);
    vkEndCommandBuffer(cmd_);
    VkSubmitInfo si{VK_STRUCTURE_TYPE_SUBMIT_INFO};
    si.commandBufferCount = 1;
    si.pCommandBuffers = &cmd_;
    vkResetFences(ctx_.device, 1, &fence_);
    VkResult r;
    {
        std::lock_guard<std::mutex> q(queue_mutex(ctx_.device));
        r = vkQueueSubmit(ctx_.queue, 1, &si, fence_);
    }
    if (r == VK_ERROR_DEVICE_LOST) ctx_.lost = true;
    if (r != VK_SUCCESS) return error = "vkQueueSubmit: " + result_string(r), false;
    const auto t0 = std::chrono::steady_clock::now();
    r = vkWaitForFences(ctx_.device, 1, &fence_, VK_TRUE, 10'000'000'000ull);
    const double ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
    if (ms > 500.0) diag::gpu_note("GPU job (OneShot) ran %.0f ms", ms);
    t_last_ms = ms;
    t_last_gpu_ms = 0.0;
    uint64_t ts[2] = {};
    if (stamps_ && r == VK_SUCCESS &&
        vkGetQueryPoolResults(ctx_.device, stamps_, 0, 2, sizeof ts, ts, sizeof ts[0], VK_QUERY_RESULT_64_BIT) ==
            VK_SUCCESS)
        t_last_gpu_ms = double((ts[1] - ts[0]) & stamp_mask_) * ms_per_tick_;
    ++t_jobs.count;
    t_jobs.total_ms += ms;
    if (ms > 50.0) ++t_jobs.over_50ms;
    if (ms > t_jobs.max_ms) {
        t_jobs.max_ms = ms;
        t_jobs.max_label = t_label;
    }
    if (r != VK_SUCCESS) {
        diag::gpu_note("GPU job (OneShot) not finished after 10 s: %s", result_string(r).c_str());
        // The callers free pool, fence, buffers and images after the error: on a timeout first wait for the end, so
        // nothing disappears that the GPU still uses (error stays reported). The wait is bounded: a GPU hang without
        // VK_ERROR_DEVICE_LOST must not block the development forever. If the job does not end in time, the device
        // counts as lost and its resources are leaked (Context::hung). With VK_ERROR_DEVICE_LOST nothing runs anymore.
        if (r == VK_TIMEOUT) {
            const VkResult late = vkWaitForFences(ctx_.device, 1, &fence_, VK_TRUE, 30'000'000'000ull);
            diag::gpu_note("GPU job (OneShot) finished afterwards: %s", result_string(late).c_str());
            if (late != VK_SUCCESS) {
                ctx_.lost = true;
                ctx_.hung = late != VK_ERROR_DEVICE_LOST;
            }
        } else if (r == VK_ERROR_DEVICE_LOST) {
            ctx_.lost = true;
        }
        return error = "vkWaitForFences: " + result_string(r), false;
    }
    return true;
}

void transition(VkCommandBuffer cmd, VkImage image, VkImageLayout from, VkImageLayout to, uint32_t layers) {
    VkImageMemoryBarrier b{VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER};
    b.oldLayout = from;
    b.newLayout = to;
    b.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    b.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    b.image = image;
    b.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, layers};
    b.srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
    b.dstAccessMask = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT |
                      VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
    vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0, 0, nullptr, 0,
                         nullptr, 1, &b);
}

bool upload_image(const Context& ctx, Image& im, const void* data, size_t bytes, std::string& error) {
    return upload_image_fill(ctx, im, bytes, [&](void* dst) { std::memcpy(dst, data, bytes); }, error);
}

bool upload_image_fill(const Context& ctx, Image& im, size_t bytes, const std::function<void(void*)>& fill,
                       std::string& error) {
    Buffer staging;
    if (!create_host_buffer(ctx, bytes, VK_BUFFER_USAGE_TRANSFER_SRC_BIT, staging, error)) return false;
    fill(staging.mapped);
    OneShot shot(ctx);
    VkCommandBuffer cmd = shot.begin(error);
    if (!cmd) return destroy_buffer(ctx, staging), false;
    transition(cmd, im.image, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, im.layers);
    VkBufferImageCopy region{};
    region.imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, im.layers};
    region.imageExtent = {im.width, im.height, im.depth};
    vkCmdCopyBufferToImage(cmd, staging.buffer, im.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, &region);
    transition(cmd, im.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, im.layers);
    const bool ok = shot.submit_and_wait(error);
    destroy_buffer(ctx, staging);
    return ok;
}

}  // namespace nlg::vk
