#include "viewfinder/viewfinder.h"

#include <android/log.h>
#include <sys/system_properties.h>
#include <vulkan/vulkan_android.h>

#include <algorithm>
#include <array>
#include <chrono>
#include <cstdio>
#include <future>
#include <map>
#include <memory>
#include <utility>
#include <cmath>

#include "util/activity.h"
#include "core/diag.h"
#include "util/trace.h"
#include "develop/output.h"
#include "develop/raw.h"
#include "film/passes.h"
#include "viewfinder_frag.h"  // generated from shaders/viewfinder.frag
#include "viewfinder_vert.h"  // generated from shaders/viewfinder.vert

#define LOG_TAG "nlg.viewfinder"
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

namespace nlg::viewfinder {

namespace {
constexpr size_t kMaxImports = 12;      // ImageReader uses a few buffers in a circle
constexpr uint32_t kMaxDescriptorSets = 32;
constexpr int64_t kStartupHoldNs = 2'000'000'000;  // start: black instead of the raw image for at most this long
constexpr int64_t kStartupFilmNs = 6'000'000'000;  // … while the film pipeline is still being compiled
constexpr int64_t kFilmWaitNs = 500'000'000;  // film without pipeline: hold the previous image this long, then the raw image
// During a photo development recompute the prepasses only every so-many-th image (docs/38 §13)
constexpr uint32_t kExtrasEveryDeveloping = 3;
constexpr uint64_t kDetachWaitNs = 1'000'000'000;  // releasing the surface: wait for the GPU at most this long

#define VF_CHECK(call, what)                                          \
    do {                                                              \
        VkResult r_ = (call);                                         \
        if (r_ != VK_SUCCESS) {                                       \
            error = std::string(what) + ": " + vk::result_string(r_); \
            return {};                                                \
        }                                                             \
    } while (0)

// Pipeline layout of the viewfinder: count descriptor set layouts, push constants (2 × vec4) for the vertex shader
VkResult make_layout(VkDevice device, const VkDescriptorSetLayout* layouts, uint32_t count, VkPipelineLayout& out) {
    VkPushConstantRange pcr{VK_SHADER_STAGE_VERTEX_BIT, 0, 2 * 4 * sizeof(float)};
    VkPipelineLayoutCreateInfo plci{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};
    plci.setLayoutCount = count;
    plci.pSetLayouts = layouts;
    plci.pushConstantRangeCount = 1;
    plci.pPushConstantRanges = &pcr;
    return vkCreatePipelineLayout(device, &plci, nullptr, &out);
}
}  // namespace

// An imported camera buffer (stays valid via AHardwareBuffer_acquire as long as it is in the cache)
struct Viewfinder::Imported {
    AHardwareBuffer* buffer = nullptr;
    VkImage image = VK_NULL_HANDLE;
    VkDeviceMemory memory = VK_NULL_HANDLE;
    VkImageView view = VK_NULL_HANDLE;
    VkDescriptorSet set = VK_NULL_HANDLE;
    FormatPipeline* pipeline = nullptr;
};

// Pipeline per buffer format: the YCbCr sampler is built immutably into the descriptor layout. The film pipeline
// applies to every film (shared set layout, preview::FilmSetLayout) and persists across film changes.
struct Viewfinder::FormatPipeline {
    uint64_t external_format = 0;
    VkFormat format = VK_FORMAT_UNDEFINED;
    VkSamplerYcbcrConversion conversion = VK_NULL_HANDLE;
    VkSampler sampler = VK_NULL_HANDLE;
    VkDescriptorSetLayout set_layout = VK_NULL_HANDLE;
    VkPipelineLayout layout = VK_NULL_HANDLE;
    VkPipeline pipeline = VK_NULL_HANDLE;
    VkPipelineLayout film_layout = VK_NULL_HANDLE;  // set 0 camera, set 1 film tables
    VkPipeline film_pipeline = VK_NULL_HANDLE;
    // Film pipeline in the background (2026-11-18): without a cache, compiling the film shader takes 3–4 s on the Pixel. In
    // the drawing thread the viewfinder then stood still that long, e.g. on the first switch to the front camera after an update
    // (own buffer format, own pipeline). The job has its own shader module (film_frag); film_layout
    // is created beforehand in the drawing thread. Valid as long as the job runs or its result has not been picked up.
    struct Build {
        VkPipeline pipeline = VK_NULL_HANDLE;  // empty = error
        std::string error;
    };
    std::future<Build> film_build;
    VkShaderModule film_frag = VK_NULL_HANDLE;
    bool film_failed = false;  // build failed: no new attempt per frame (3–4 s each) until the next set_film
    // Film pipeline specialized to the modules that are on (docs/49 MOD-14, constants NLG_ON_<id>): modules that are off
    // are not compiled in. Built in the background like film_build; until it fits the current set, film_pipeline draws.
    VkPipeline spec_pipeline = VK_NULL_HANDLE;
    std::array<VkBool32, preview::kModuleHookCount> spec_on{};  // set of spec_pipeline
    std::future<Build> spec_build;
    std::array<VkBool32, preview::kModuleHookCount> spec_build_on{};  // set of the running build
    VkShaderModule spec_frag = VK_NULL_HANDLE;
    bool spec_failed = false;  // build failed: stay with the generic pipeline for this format
};

// Timing per frame (docs/32 §3, docs/38 §3). GPU: four timestamps in the command buffer (start, after the
// metering grid, after the prepasses, after the film pass), read after waiting for the fence. CPU: recording
// until submission, waiting for the swapchain image, waiting for the GPU. Without queue timestamps only the CPU times.
struct Viewfinder::Timing {
    static constexpr uint32_t kStamps = 4;
    VkQueryPool pool = VK_NULL_HANDLE;
    double ms_per_tick = 0.0;
    uint64_t mask = ~uint64_t(0);
    bool written = false;  // this frame has written GPU timestamps
    double cpu_record = 0.0, wait_image = 0.0, wait_gpu = 0.0;  // sums in ms over the 5 s window
    double gpu_meter = 0.0, gpu_pre = 0.0, gpu_film = 0.0;
    int frames = 0, gpu_frames = 0;
    // 5 s log window of the frame times (per viewfinder, not shared between viewfinder objects)
    double win_max = 0.0, win_sum = 0.0;
    int win_n = 0, win_over = 0;
    std::chrono::steady_clock::time_point win_start = std::chrono::steady_clock::now();
    std::array<double, 256> recent{};  // last frame times (ms) for p50 and p95, ring
    size_t recent_n = 0;

    explicit Timing(const vk::Context& ctx) {
        VkPhysicalDeviceProperties props{};
        vkGetPhysicalDeviceProperties(ctx.physical, &props);
        uint32_t count = 0;
        vkGetPhysicalDeviceQueueFamilyProperties(ctx.physical, &count, nullptr);
        std::vector<VkQueueFamilyProperties> families(count);
        vkGetPhysicalDeviceQueueFamilyProperties(ctx.physical, &count, families.data());
        const uint32_t bits = ctx.queue_family < count ? families[ctx.queue_family].timestampValidBits : 0;
        if (bits == 0 || props.limits.timestampPeriod <= 0.0f) return;
        VkQueryPoolCreateInfo qpci{VK_STRUCTURE_TYPE_QUERY_POOL_CREATE_INFO};
        qpci.queryType = VK_QUERY_TYPE_TIMESTAMP;
        qpci.queryCount = kStamps;
        if (vkCreateQueryPool(ctx.device, &qpci, nullptr, &pool) != VK_SUCCESS) {
            pool = VK_NULL_HANDLE;
            return;
        }
        ms_per_tick = double(props.limits.timestampPeriod) * 1e-6;
        mask = bits >= 64 ? ~uint64_t(0) : (uint64_t(1) << bits) - 1;
    }
    void stamp(VkCommandBuffer cmd, uint32_t index) const {
        if (pool) vkCmdWriteTimestamp(cmd, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, pool, index);
    }
};

Viewfinder::Viewfinder(const vk::Context& ctx) : ctx_(ctx) {
    get_ahb_properties_ = reinterpret_cast<PFN_vkGetAndroidHardwareBufferPropertiesANDROID>(
        vkGetDeviceProcAddr(ctx_.device, "vkGetAndroidHardwareBufferPropertiesANDROID"));
}

Viewfinder::~Viewfinder() {
    detach();
    std::lock_guard<std::mutex> lock(mutex_);
    if (!gpu_idle_locked()) {
        // The GPU is hung (detach abandoned the last frame): its command buffer may still use imports, pipelines, film
        // tables and prepass images. Leak them like detach_locked does (VF-11); destroy_context then leaks the device.
        diag::gpu_note("Viewfinder: GPU not finished when destroyed; GPU objects are abandoned");
        ctx_.hung = true;
        { std::lock_guard<std::mutex> warm(warm_mutex_); }  // a running set_film is done with the pipelines
        for (FormatPipeline* fp : pipelines_) {  // compile jobs capture this: let them finish, keep their results
            if (fp->film_build.valid()) fp->film_build.wait();
            if (fp->spec_build.valid()) fp->spec_build.wait();
        }
        (void)film_.release();
        (void)extras_.release();
#if NLG_BOKEH
        (void)view_bokeh_.release();
#endif
        (void)multi_.release();
        (void)meter_.release();
        if (fading_) {
            (void)fading_->film.release();
            (void)fading_->extras.release();
        }
        return;
    }
    clear_imports();
    // own reference from set_ghost (not yet loaded or not released after an aborted image)
    if (ghost_buffer_) AHardwareBuffer_release(ghost_buffer_);
    ghost_buffer_ = nullptr;
    clear_pipelines();  // waits for running pipeline jobs, which use render_pass_
    if (render_pass_) vkDestroyRenderPass(ctx_.device, render_pass_, nullptr);
    if (timing_ && timing_->pool) vkDestroyQueryPool(ctx_.device, timing_->pool, nullptr);
    if (descriptor_pool_) vkDestroyDescriptorPool(ctx_.device, descriptor_pool_, nullptr);
    if (vert_) vkDestroyShaderModule(ctx_.device, vert_, nullptr);
    if (frag_) vkDestroyShaderModule(ctx_.device, frag_, nullptr);
}

void Viewfinder::set_orientation(int rotation_degrees, bool mirror) {
    std::lock_guard<std::mutex> lock(mutex_);
    geometry_.rotation_degrees = rotation_degrees;
    geometry_.mirror = mirror;
}

// Own small lock (docs/38 §13): the main thread polls every 500 ms; behind mutex_ it waited for whole frames.
Stats Viewfinder::stats() const {
    std::lock_guard<std::mutex> lock(stats_mutex_);
    return stats_pub_;
}

void Viewfinder::publish_stats() {
    std::lock_guard<std::mutex> lock(stats_mutex_);
    stats_pub_ = stats_;
}

bool Viewfinder::attach(ANativeWindow* window, std::string& error) {
    std::lock_guard<std::mutex> lock(mutex_);
    if (!ctx_.display) {
        error = "Vulkan context lacks display extensions";
        return false;
    }
    if (!get_ahb_properties_) {
        error = "vkGetAndroidHardwareBufferPropertiesANDROID is missing";
        return false;
    }
    if (window_) {
        error = "viewfinder is already attached to a surface";
        return false;
    }
    ANativeWindow_acquire(window);
    window_ = window;

    VkAndroidSurfaceCreateInfoKHR sci{VK_STRUCTURE_TYPE_ANDROID_SURFACE_CREATE_INFO_KHR};
    sci.window = window_;
    VkResult r = vkCreateAndroidSurfaceKHR(ctx_.instance, &sci, nullptr, &surface_);
    if (r != VK_SUCCESS) {
        error = "vkCreateAndroidSurfaceKHR: " + vk::result_string(r);
        ANativeWindow_release(window_);
        window_ = nullptr;
        return false;
    }
    VkBool32 supported = VK_FALSE;
    vkGetPhysicalDeviceSurfaceSupportKHR(ctx_.physical, ctx_.queue_family, surface_, &supported);
    if (!supported) {
        error = "queue cannot present to this surface";
        detach_locked();
        return false;
    }

    if (!vert_ && !preview::make_module(ctx_, shader_viewfinder_vert, shader_viewfinder_vert_size, vert_, error)) {
        vert_ = VK_NULL_HANDLE;
        error = "vertex shader";
        detach_locked();
        return false;
    }
    if (!frag_ && !preview::make_module(ctx_, shader_viewfinder_frag, shader_viewfinder_frag_size, frag_, error)) {
        frag_ = VK_NULL_HANDLE;
        error = "fragment shader";
        detach_locked();
        return false;
    }
    if (!descriptor_pool_) {
        VkDescriptorPoolSize ps{VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, kMaxDescriptorSets};
        VkDescriptorPoolCreateInfo dpci{VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO};
        dpci.flags = VK_DESCRIPTOR_POOL_CREATE_FREE_DESCRIPTOR_SET_BIT;
        dpci.maxSets = kMaxDescriptorSets;
        dpci.poolSizeCount = 1;
        dpci.pPoolSizes = &ps;
        if (vkCreateDescriptorPool(ctx_.device, &dpci, nullptr, &descriptor_pool_) != VK_SUCCESS) {
            descriptor_pool_ = VK_NULL_HANDLE;
            error = "descriptor pool";
            detach_locked();
            return false;
        }
    }

    // Error: release everything again (detach_locked also frees what was already created)
    auto check = [&](VkResult r, const char* what) {
        if (r == VK_SUCCESS) return true;
        error = std::string(what) + ": " + vk::result_string(r);
        detach_locked();
        return false;
    };
    VkCommandPoolCreateInfo cpci{VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};
    cpci.flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;
    cpci.queueFamilyIndex = ctx_.queue_family;
    if (!check(vkCreateCommandPool(ctx_.device, &cpci, nullptr, &cmd_pool_), "vkCreateCommandPool")) return false;
    VkCommandBufferAllocateInfo cbai{VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};
    cbai.commandPool = cmd_pool_;
    cbai.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
    cbai.commandBufferCount = 1;
    if (!check(vkAllocateCommandBuffers(ctx_.device, &cbai, &cmd_), "vkAllocateCommandBuffers")) return false;
    VkSemaphoreCreateInfo semci{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
    if (!check(vkCreateSemaphore(ctx_.device, &semci, nullptr, &acquired_), "vkCreateSemaphore") ||
        !check(vkCreateSemaphore(ctx_.device, &semci, nullptr, &rendered_), "vkCreateSemaphore"))
        return false;
    VkFenceCreateInfo fci{VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
    if (!check(vkCreateFence(ctx_.device, &fci, nullptr, &fence_), "vkCreateFence")) return false;

    stats_ = Stats{};  // before the swapchain: it enters the surface size
    last_timestamp_ = 0;
    const bool ok = create_swapchain(error);
    publish_stats();
    return ok;
}

bool Viewfinder::create_render_pass(std::string& error) {
    VkAttachmentDescription color{};
    color.format = surface_format_;
    color.samples = VK_SAMPLE_COUNT_1_BIT;
    color.loadOp = VK_ATTACHMENT_LOAD_OP_CLEAR;
    color.storeOp = VK_ATTACHMENT_STORE_OP_STORE;
    color.stencilLoadOp = VK_ATTACHMENT_LOAD_OP_DONT_CARE;
    color.stencilStoreOp = VK_ATTACHMENT_STORE_OP_DONT_CARE;
    color.initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;
    color.finalLayout = VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
    VkAttachmentReference ref{0, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL};
    VkSubpassDescription sub{};
    sub.pipelineBindPoint = VK_PIPELINE_BIND_POINT_GRAPHICS;
    sub.colorAttachmentCount = 1;
    sub.pColorAttachments = &ref;
    VkSubpassDependency dep{};
    dep.srcSubpass = VK_SUBPASS_EXTERNAL;
    dep.dstSubpass = 0;
    dep.srcStageMask = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
    dep.dstStageMask = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
    dep.dstAccessMask = VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
    VkRenderPassCreateInfo rpci{VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO};
    rpci.attachmentCount = 1;
    rpci.pAttachments = &color;
    rpci.subpassCount = 1;
    rpci.pSubpasses = &sub;
    rpci.dependencyCount = 1;
    rpci.pDependencies = &dep;
    VkResult r = vkCreateRenderPass(ctx_.device, &rpci, nullptr, &render_pass_);
    if (r != VK_SUCCESS) {
        error = "vkCreateRenderPass: " + vk::result_string(r);
        return false;
    }
    return true;
}

bool Viewfinder::create_swapchain(std::string& error) {
    trace::Scope trace("nlg.vf.swapchain");
    events_ |= kEvSwapchain;
    if (!surface_) return error = "no surface", false;
    VkSurfaceCapabilitiesKHR caps{};
    VkResult qr = vkGetPhysicalDeviceSurfaceCapabilitiesKHR(ctx_.physical, surface_, &caps);
    if (qr != VK_SUCCESS) return error = "vkGetPhysicalDeviceSurfaceCapabilitiesKHR: " + vk::result_string(qr), false;
    uint32_t fcount = 0;
    qr = vkGetPhysicalDeviceSurfaceFormatsKHR(ctx_.physical, surface_, &fcount, nullptr);
    std::vector<VkSurfaceFormatKHR> formats(qr == VK_SUCCESS ? fcount : 0);
    if (!formats.empty()) qr = vkGetPhysicalDeviceSurfaceFormatsKHR(ctx_.physical, surface_, &fcount, formats.data());
    formats.resize(qr == VK_SUCCESS || qr == VK_INCOMPLETE ? std::min<size_t>(fcount, formats.size()) : 0);
    if (formats.empty()) {
        error = "surface offers no formats";
        return false;
    }
    // Camera image is already gamma-encoded: UNORM output passes it through unchanged (color management from M2).
    VkSurfaceFormatKHR chosen = formats[0];
    for (const auto& f : formats)
        if (f.format == VK_FORMAT_R8G8B8A8_UNORM) chosen = f;

    // Portrait surface without pre-rotation; the compositor rotates only when the device is rotated (the app is locked to portrait).
    VkSurfaceTransformFlagBitsKHR pre = (caps.supportedTransforms & VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR)
                                            ? VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR
                                            : caps.currentTransform;
    // The Android loader returns SUBOPTIMAL on every present while the pre-transform differs from the transform hint
    // (screens >= 600 dp ignore the portrait lock); a new swapchain would not change that (VF-03)
    transform_mismatch_ = pre != caps.currentTransform;
    // Size from the window, not from currentExtent: after SurfaceHolder.setFixedSize the Android loader still reports
    // the old size there (emulator API 37: window 810x1080, currentExtent 1080x1440). Android scales to the window,
    // so any size within min/maxImageExtent is valid (VF-01).
    window_w_ = ANativeWindow_getWidth(window_);
    window_h_ = ANativeWindow_getHeight(window_);
    VkExtent2D extent = caps.currentExtent;
    if (window_w_ > 0 && window_h_ > 0 && (pre == VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR || extent.width == 0xFFFFFFFFu)) {
        extent.width = std::clamp(static_cast<uint32_t>(window_w_), caps.minImageExtent.width,
                                  std::max(caps.minImageExtent.width, caps.maxImageExtent.width));
        extent.height = std::clamp(static_cast<uint32_t>(window_h_), caps.minImageExtent.height,
                                   std::max(caps.minImageExtent.height, caps.maxImageExtent.height));
    }
    if (extent.width == 0 || extent.height == 0 || extent.width == 0xFFFFFFFFu)
        return error = "surface has no size", false;
    VkCompositeAlphaFlagBitsKHR alpha = VK_COMPOSITE_ALPHA_INHERIT_BIT_KHR;
    for (auto a : {VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR, VK_COMPOSITE_ALPHA_INHERIT_BIT_KHR})
        if (caps.supportedCompositeAlpha & a) {
            alpha = a;
            break;
        }
    uint32_t mode_count = 0;
    qr = vkGetPhysicalDeviceSurfacePresentModesKHR(ctx_.physical, surface_, &mode_count, nullptr);
    std::vector<VkPresentModeKHR> modes(qr == VK_SUCCESS ? mode_count : 0);
    if (!modes.empty()) qr = vkGetPhysicalDeviceSurfacePresentModesKHR(ctx_.physical, surface_, &mode_count, modes.data());
    modes.resize(qr == VK_SUCCESS || qr == VK_INCOMPLETE ? std::min<size_t>(mode_count, modes.size()) : 0);  // else FIFO
    char forced[PROP_VALUE_MAX] = {};
    __system_property_get("debug.nlg.present", forced);
    const bool mailbox = std::string(forced) != "fifo" && std::string(forced) != "fifo2" &&
                         std::find(modes.begin(), modes.end(), VK_PRESENT_MODE_MAILBOX_KHR) != modes.end();
    const VkPresentModeKHR present_mode = mailbox ? VK_PRESENT_MODE_MAILBOX_KHR : VK_PRESENT_MODE_FIFO_KHR;
    uint32_t image_count = std::max(caps.minImageCount, std::string(forced) == "fifo2" ? 2u : 3u);
    if (caps.maxImageCount) image_count = std::min(image_count, caps.maxImageCount);
    __android_log_print(ANDROID_LOG_INFO, LOG_TAG, "Swapchain: %s, %u images, %ux%u", mailbox ? "MAILBOX" : "FIFO",
                        image_count, extent.width, extent.height);

    VkSwapchainCreateInfoKHR scci{VK_STRUCTURE_TYPE_SWAPCHAIN_CREATE_INFO_KHR};
    scci.surface = surface_;
    scci.minImageCount = image_count;
    scci.imageFormat = chosen.format;
    scci.imageColorSpace = chosen.colorSpace;
    scci.imageExtent = extent;
    scci.imageArrayLayers = 1;
    scci.imageUsage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
    scci.imageSharingMode = VK_SHARING_MODE_EXCLUSIVE;
    scci.preTransform = pre;
    scci.compositeAlpha = alpha;
    scci.presentMode = present_mode;
    scci.clipped = VK_TRUE;
    scci.oldSwapchain = swapchain_;
    VkSwapchainKHR created = VK_NULL_HANDLE;
    VkResult r = vkCreateSwapchainKHR(ctx_.device, &scci, nullptr, &created);
    if (swapchain_) {
        if (wait_frame_locked(kDetachWaitNs)) {
            { std::lock_guard<std::mutex> q(vk::queue_mutex(ctx_.device)); vkDeviceWaitIdle(ctx_.device); }
            destroy_swapchain();
        } else {  // GPU hangs: do not destroy the old swapchain
            diag::gpu_note("Viewfinder: GPU not finished while renewing the swapchain; old swapchain is abandoned");
            forget_swapchain();
        }
    }
    if (r != VK_SUCCESS) {  // swapchain_ is empty now: frame() tries again (swapchain_retry_)
        error = "vkCreateSwapchainKHR: " + vk::result_string(r);
        return false;
    }
    swapchain_ = created;
    extent_ = extent;
    stats_.surface_width = static_cast<int>(extent.width);
    stats_.surface_height = static_cast<int>(extent.height);

    if (surface_format_ != chosen.format || !render_pass_) {
        if (render_pass_) {
            clear_imports();
            clear_pipelines();
            vkDestroyRenderPass(ctx_.device, render_pass_, nullptr);
            render_pass_ = VK_NULL_HANDLE;
        }
        surface_format_ = chosen.format;
        if (!create_render_pass(error)) {  // without framebuffers the swapchain is unusable
            destroy_swapchain();
            return false;
        }
    }

    uint32_t count = 0;
    VkResult ir = vkGetSwapchainImagesKHR(ctx_.device, swapchain_, &count, nullptr);
    images_.resize(ir == VK_SUCCESS ? count : 0);
    if (!images_.empty()) ir = vkGetSwapchainImagesKHR(ctx_.device, swapchain_, &count, images_.data());
    if ((ir != VK_SUCCESS && ir != VK_INCOMPLETE) || images_.empty()) {
        error = "vkGetSwapchainImagesKHR: " + vk::result_string(ir);
        destroy_swapchain();
        return false;
    }
    images_.resize(std::min<size_t>(count, images_.size()));
    for (VkImage img : images_) {
        VkImageViewCreateInfo ivci{VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO};
        ivci.image = img;
        ivci.viewType = VK_IMAGE_VIEW_TYPE_2D;
        ivci.format = surface_format_;
        ivci.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
        VkImageView view = VK_NULL_HANDLE;
        VkResult rv = vkCreateImageView(ctx_.device, &ivci, nullptr, &view);
        if (rv != VK_SUCCESS) {  // without images the swapchain is unusable: frame() demands a new surface
            error = "vkCreateImageView (swapchain): " + vk::result_string(rv);
            destroy_swapchain();
            return false;
        }
        views_.push_back(view);
        VkFramebufferCreateInfo fbci{VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO};
        fbci.renderPass = render_pass_;
        fbci.attachmentCount = 1;
        fbci.pAttachments = &view;
        fbci.width = extent_.width;
        fbci.height = extent_.height;
        fbci.layers = 1;
        VkFramebuffer fb = VK_NULL_HANDLE;
        rv = vkCreateFramebuffer(ctx_.device, &fbci, nullptr, &fb);
        if (rv != VK_SUCCESS) {
            error = "vkCreateFramebuffer (swapchain): " + vk::result_string(rv);
            destroy_swapchain();
            return false;
        }
        framebuffers_.push_back(fb);
    }
    return true;
}

void Viewfinder::destroy_swapchain() {
    for (auto fb : framebuffers_) vkDestroyFramebuffer(ctx_.device, fb, nullptr);
    for (auto v : views_) vkDestroyImageView(ctx_.device, v, nullptr);
    framebuffers_.clear();
    views_.clear();
    images_.clear();
    if (swapchain_) vkDestroySwapchainKHR(ctx_.device, swapchain_, nullptr);
    swapchain_ = VK_NULL_HANDLE;
}

void Viewfinder::detach() {
    std::lock_guard<std::mutex> lock(mutex_);
    detach_locked();
}

void Viewfinder::detach_locked() {
    if (!wait_frame_locked(kDetachWaitNs)) {
        diag::gpu_note("Viewfinder: GPU not finished after %.1f s while releasing the surface; swapchain is abandoned",
                       double(kDetachWaitNs) * 1e-9);
        abandon_locked();
        return;
    }
    if (ctx_.device) { std::lock_guard<std::mutex> q(vk::queue_mutex(ctx_.device)); vkDeviceWaitIdle(ctx_.device); }
    clear_imports();  // do not hold camera buffers of old ImageReaders in the background
    destroy_swapchain();
    if (fence_) vkDestroyFence(ctx_.device, fence_, nullptr);
    if (acquired_) vkDestroySemaphore(ctx_.device, acquired_, nullptr);
    if (rendered_) vkDestroySemaphore(ctx_.device, rendered_, nullptr);
    if (cmd_pool_) vkDestroyCommandPool(ctx_.device, cmd_pool_, nullptr);
    fence_ = VK_NULL_HANDLE;
    acquired_ = rendered_ = VK_NULL_HANDLE;
    cmd_pool_ = VK_NULL_HANDLE;
    cmd_ = VK_NULL_HANDLE;
    if (surface_) vkDestroySurfaceKHR(ctx_.instance, surface_, nullptr);
    surface_ = VK_NULL_HANDLE;
    if (window_) ANativeWindow_release(window_);
    window_ = nullptr;
}

bool Viewfinder::wait_frame_locked(uint64_t timeout_ns) {
    if (!in_flight_ || !fence_) return true;
    const VkResult r = vkWaitForFences(ctx_.device, 1, &fence_, VK_TRUE, timeout_ns);
    // A lost device runs nothing anymore: its objects may be destroyed (Vulkan spec, "Lost Device")
    if (r != VK_SUCCESS && !lost(r)) return false;
    in_flight_ = false;
    return true;
}

bool Viewfinder::lost(VkResult r) const {
    if (r == VK_ERROR_DEVICE_LOST) ctx_.lost = true;
    return ctx_.lost;
}

void Viewfinder::forget_swapchain() {
    framebuffers_.clear();
    views_.clear();
    images_.clear();
    swapchain_ = VK_NULL_HANDLE;
}

void Viewfinder::abandon_locked() {
    // GPU hangs: do not destroy anything it still uses. The objects are deliberately leaked (only in this error case);
    // afterwards a new surface can be attached.
    forget_swapchain();
    surface_ = VK_NULL_HANDLE;
    window_ = nullptr;
    // Remember the fence of the hanging image so set_film recognizes that the GPU is still reading film and extras
    if (in_flight_ && fence_) abandoned_fences_.push_back(fence_);
    fence_ = VK_NULL_HANDLE;
    acquired_ = rendered_ = VK_NULL_HANDLE;
    cmd_pool_ = VK_NULL_HANDLE;
    cmd_ = VK_NULL_HANDLE;
    in_flight_ = false;
    stuck_since_ = {};
}

void Viewfinder::release_import(Imported* im) {
    if (im->set) vkFreeDescriptorSets(ctx_.device, descriptor_pool_, 1, &im->set);
    if (im->view) vkDestroyImageView(ctx_.device, im->view, nullptr);
    if (im->image) vkDestroyImage(ctx_.device, im->image, nullptr);
    if (im->memory) vkFreeMemory(ctx_.device, im->memory, nullptr);
    if (im->buffer) AHardwareBuffer_release(im->buffer);
    delete im;
}

bool Viewfinder::gpu_idle_locked() {
    if (!wait_frame_locked(0)) return false;
    while (!abandoned_fences_.empty()) {
        const VkFence f = abandoned_fences_.back();
        if (vkGetFenceStatus(ctx_.device, f) != VK_SUCCESS) return false;
        vkDestroyFence(ctx_.device, f, nullptr);
        abandoned_fences_.pop_back();
    }
    return true;
}

void Viewfinder::clear_imports() {
    for (Imported* im : imports_) release_import(im);
    imports_.clear();
}

void Viewfinder::clear_pipelines() {
    // Let a set_film that is just preparing prepasses with the set layout of a format finish first
    std::lock_guard<std::mutex> warm(warm_mutex_);
    ++pipelines_gen_;
    last_set_layout_ = VK_NULL_HANDLE;
    clear_fading();  // depends on the format pipelines
    // Pipelines of the prepasses and of the ghost image depend on the set layouts of the formats (the key is the handle)
    if (extras_) extras_->forget_pipelines();
    if (multi_) multi_->forget_pipelines();
    extras_drawn_ = nullptr;
    if (meter_) meter_->forget_layouts();
    for (FormatPipeline* fp : pipelines_) {
        if (fp->film_build.valid()) {  // wait for the running job (uses render pass and vertex shader) and discard it
            const FormatPipeline::Build b = fp->film_build.get();
            if (b.pipeline) vkDestroyPipeline(ctx_.device, b.pipeline, nullptr);
        }
        if (fp->spec_build.valid()) {
            const FormatPipeline::Build b = fp->spec_build.get();
            if (b.pipeline) vkDestroyPipeline(ctx_.device, b.pipeline, nullptr);
        }
        if (fp->spec_frag) vkDestroyShaderModule(ctx_.device, fp->spec_frag, nullptr);
        if (fp->spec_pipeline) vkDestroyPipeline(ctx_.device, fp->spec_pipeline, nullptr);
        if (fp->film_frag) vkDestroyShaderModule(ctx_.device, fp->film_frag, nullptr);
        if (fp->film_pipeline) vkDestroyPipeline(ctx_.device, fp->film_pipeline, nullptr);
        if (fp->film_layout) vkDestroyPipelineLayout(ctx_.device, fp->film_layout, nullptr);
        if (fp->pipeline) vkDestroyPipeline(ctx_.device, fp->pipeline, nullptr);
        if (fp->layout) vkDestroyPipelineLayout(ctx_.device, fp->layout, nullptr);
        if (fp->set_layout) vkDestroyDescriptorSetLayout(ctx_.device, fp->set_layout, nullptr);
        if (fp->sampler) vkDestroySampler(ctx_.device, fp->sampler, nullptr);
        if (fp->conversion) vkDestroySamplerYcbcrConversion(ctx_.device, fp->conversion, nullptr);
        delete fp;
    }
    pipelines_.clear();
}

Viewfinder::FormatPipeline* Viewfinder::pipeline_for(AHardwareBuffer* buffer, std::string& error) {
    // Already imported buffer (normal case, the ImageReader uses a few buffers in a circle): the format is fixed,
    // without vkGetAndroidHardwareBufferPropertiesANDROID per image. The import holds a reference to the buffer, the same
    // pointer is therefore the same buffer.
    for (Imported* im : imports_)
        if (im->buffer == buffer) return im->pipeline;
    VkAndroidHardwareBufferFormatPropertiesANDROID fmt{VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_FORMAT_PROPERTIES_ANDROID};
    VkAndroidHardwareBufferPropertiesANDROID props{VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_PROPERTIES_ANDROID};
    props.pNext = &fmt;
    VF_CHECK(get_ahb_properties_(ctx_.device, buffer, &props), "vkGetAndroidHardwareBufferPropertiesANDROID");
    const uint64_t external = fmt.format == VK_FORMAT_UNDEFINED ? fmt.externalFormat : 0;
    for (FormatPipeline* fp : pipelines_)
        if (fp->external_format == external && fp->format == fmt.format) return fp;

    auto* fp = new FormatPipeline();
    // On an error free the objects already created (like clear_pipelines); only at the end into pipelines_
    struct Cleanup {
        VkDevice device;
        FormatPipeline*& fp;
        ~Cleanup() {
            if (!fp) return;
            if (fp->pipeline) vkDestroyPipeline(device, fp->pipeline, nullptr);
            if (fp->layout) vkDestroyPipelineLayout(device, fp->layout, nullptr);
            if (fp->set_layout) vkDestroyDescriptorSetLayout(device, fp->set_layout, nullptr);
            if (fp->sampler) vkDestroySampler(device, fp->sampler, nullptr);
            if (fp->conversion) vkDestroySamplerYcbcrConversion(device, fp->conversion, nullptr);
            delete fp;
        }
    } cleanup{ctx_.device, fp};
    events_ |= kEvPipeline;
    fp->external_format = external;
    fp->format = fmt.format;
    stats_.external_format = external;
    stats_.vk_format = static_cast<uint32_t>(fmt.format);

    // YCbCr conversion per the driver's suggestions, only for external (opaque) and YCbCr formats.
    // Simple RGB formats (e.g. the emulator camera) are read directly; a conversion would be invalid there.
    const bool ycbcr_format = fmt.format >= VK_FORMAT_G8B8G8R8_422_UNORM && fmt.format <= VK_FORMAT_G16_B16_R16_3PLANE_444_UNORM;
    const bool needs_conversion = external != 0 || ycbcr_format;
    const bool linear = needs_conversion
                            ? (fmt.formatFeatures & VK_FORMAT_FEATURE_SAMPLED_IMAGE_YCBCR_CONVERSION_LINEAR_FILTER_BIT) != 0
                            : true;
    const VkFilter filter = linear ? VK_FILTER_LINEAR : VK_FILTER_NEAREST;
    VkExternalFormatANDROID ext_fmt{VK_STRUCTURE_TYPE_EXTERNAL_FORMAT_ANDROID};
    ext_fmt.externalFormat = external;
    VkSamplerYcbcrConversionCreateInfo ycci{VK_STRUCTURE_TYPE_SAMPLER_YCBCR_CONVERSION_CREATE_INFO};
    ycci.pNext = &ext_fmt;
    ycci.format = fmt.format;
    ycci.ycbcrModel = fmt.suggestedYcbcrModel;
    ycci.ycbcrRange = fmt.suggestedYcbcrRange;
    ycci.components = fmt.samplerYcbcrConversionComponents;
    ycci.xChromaOffset = fmt.suggestedXChromaOffset;
    ycci.yChromaOffset = fmt.suggestedYChromaOffset;
    ycci.chromaFilter = filter;
    ycci.forceExplicitReconstruction = VK_FALSE;
    stats_.ycbcr_conversion = needs_conversion;
    if (needs_conversion)
        VF_CHECK(vkCreateSamplerYcbcrConversion(ctx_.device, &ycci, nullptr, &fp->conversion), "vkCreateSamplerYcbcrConversion");

    VkSamplerYcbcrConversionInfo conv_info{VK_STRUCTURE_TYPE_SAMPLER_YCBCR_CONVERSION_INFO};
    conv_info.conversion = fp->conversion;
    VkSamplerCreateInfo sci{VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO};
    sci.pNext = fp->conversion ? &conv_info : nullptr;
    sci.magFilter = filter;
    sci.minFilter = filter;
    sci.mipmapMode = VK_SAMPLER_MIPMAP_MODE_NEAREST;
    sci.addressModeU = sci.addressModeV = sci.addressModeW = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
    sci.maxLod = 0.0f;
    VF_CHECK(vkCreateSampler(ctx_.device, &sci, nullptr, &fp->sampler), "vkCreateSampler");

    VkDescriptorSetLayoutBinding binding{};
    binding.binding = 0;
    binding.descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
    binding.descriptorCount = 1;
    binding.stageFlags = VK_SHADER_STAGE_FRAGMENT_BIT;
    binding.pImmutableSamplers = &fp->sampler;
    VkDescriptorSetLayoutCreateInfo dslci{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO};
    dslci.bindingCount = 1;
    dslci.pBindings = &binding;
    VF_CHECK(vkCreateDescriptorSetLayout(ctx_.device, &dslci, nullptr, &fp->set_layout), "vkCreateDescriptorSetLayout");

    VF_CHECK(make_layout(ctx_.device, &fp->set_layout, 1, fp->layout), "vkCreatePipelineLayout");

    if (!create_pipeline(fp->layout, frag_, fp->pipeline, error)) return nullptr;
    pipelines_.push_back(fp);
    FormatPipeline* const done = fp;
    fp = nullptr;  // now belongs to pipelines_
    return done;
}

bool Viewfinder::film_pipeline_ready(FormatPipeline& fp, std::string& error) {
    if (fp.film_pipeline) return true;
    if (fp.film_failed) return false;  // reported once; camera image without film until the next set_film
    if (fp.film_build.valid()) {
        if (fp.film_build.wait_for(std::chrono::seconds(0)) != std::future_status::ready) return false;  // still running
        const FormatPipeline::Build b = fp.film_build.get();
        vkDestroyShaderModule(ctx_.device, fp.film_frag, nullptr);  // the pipeline no longer needs the module
        fp.film_frag = VK_NULL_HANDLE;
        if (!b.pipeline) {
            vkDestroyPipelineLayout(ctx_.device, fp.film_layout, nullptr);
            fp.film_layout = VK_NULL_HANDLE;
            fp.film_failed = true;
            error = b.error;
            return false;
        }
        fp.film_pipeline = b.pipeline;
        return true;
    }

    VkDescriptorSetLayout layouts[2] = {fp.set_layout, film_set_layout_->layout()};
    const VkResult r = make_layout(ctx_.device, layouts, 2, fp.film_layout);
    if (r != VK_SUCCESS) {
        fp.film_layout = VK_NULL_HANDLE;
        fp.film_failed = true;
        return error = "vkCreatePipelineLayout (film): " + vk::result_string(r), false;
    }
    const uint32_t* code = nullptr;
    size_t size = 0;
    preview::FilmPass::fragment_code(code, size);
    if (!preview::make_module(ctx_, reinterpret_cast<const unsigned char*>(code), size, fp.film_frag, error)) {
        vkDestroyPipelineLayout(ctx_.device, fp.film_layout, nullptr);
        fp.film_layout = VK_NULL_HANDLE;
        fp.film_frag = VK_NULL_HANDLE;
        fp.film_failed = true;
        return false;
    }
    events_ |= kEvPipeline;
    // Built with a blend constant (1 in the viewfinder, i.e. opaque): the crossfade on a film change uses the same pipeline.
    // vert_, render_pass_ and cache stay until clear_pipelines waits for the job.
    fp.film_build = std::async(std::launch::async, [this, layout = fp.film_layout, frag = fp.film_frag] {
        FormatPipeline::Build b;
        VkPipeline p = VK_NULL_HANDLE;
        if (create_pipeline(layout, frag, p, b.error, true)) b.pipeline = p;
        return b;
    });
    return false;
}

VkPipeline Viewfinder::film_pipeline_for(FormatPipeline& fp, const std::array<VkBool32, preview::kModuleHookCount>& on) {
    if (fp.spec_build.valid() && fp.spec_build.wait_for(std::chrono::seconds(0)) == std::future_status::ready) {
        const FormatPipeline::Build b = fp.spec_build.get();
        vkDestroyShaderModule(ctx_.device, fp.spec_frag, nullptr);
        fp.spec_frag = VK_NULL_HANDLE;
        if (b.pipeline) {
            // frame() waited for the previous image: no command buffer uses the old pipeline any more
            if (fp.spec_pipeline) vkDestroyPipeline(ctx_.device, fp.spec_pipeline, nullptr);
            fp.spec_pipeline = b.pipeline;
            fp.spec_on = fp.spec_build_on;
        } else {
            fp.spec_failed = true;
            __android_log_print(ANDROID_LOG_WARN, LOG_TAG, "Specialized film pipeline: %s", b.error.c_str());
        }
    }
    if (fp.spec_pipeline && fp.spec_on == on) return fp.spec_pipeline;
    if (!fp.spec_build.valid() && !fp.spec_failed) {
        const uint32_t* code = nullptr;
        size_t size = 0;
        preview::FilmPass::fragment_code(code, size);
        std::string error;
        if (preview::make_module(ctx_, reinterpret_cast<const unsigned char*>(code), size, fp.spec_frag, error)) {
            fp.spec_build_on = on;
            fp.spec_build = std::async(std::launch::async, [this, layout = fp.film_layout, frag = fp.spec_frag, on] {
                FormatPipeline::Build b;
                const preview::ModuleSpecialization spec(on);
                VkPipeline p = VK_NULL_HANDLE;
                if (create_pipeline(layout, frag, p, b.error, true, &spec.info)) b.pipeline = p;
                return b;
            });
        } else {
            fp.spec_frag = VK_NULL_HANDLE;
            fp.spec_failed = true;
        }
    }
    return fp.film_pipeline;
}

void Viewfinder::clear_fading() { fading_.reset(); }

bool Viewfinder::create_pipeline(VkPipelineLayout layout, VkShaderModule frag, VkPipeline& out, std::string& error,
                                 bool blend_constant, const VkSpecializationInfo* spec) {
    // Full-screen triangle like the prepasses; with blend constant for the crossfade on a film change
    const auto tp = std::chrono::steady_clock::now();
    if (!preview::make_fullscreen_pipeline(ctx_, vert_, frag, render_pass_, layout, out, error,
                                           blend_constant ? preview::Blend::Constant : preview::Blend::None, 1, spec))
        return false;
    const double pms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - tp).count();
    if (pms > 2.0) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, "Pipeline: %.1f ms", pms);
    if (pms > 50.0) vk::save_pipeline_cache(ctx_);  // newly compiled: save for the next start
    return true;
}

Viewfinder::Imported* Viewfinder::import(AHardwareBuffer* buffer, FormatPipeline& fp, std::string& error) {
    for (Imported* im : imports_)
        if (im->buffer == buffer && im->pipeline == &fp) return im;
    if (imports_.size() >= kMaxImports) {
        if (!wait_frame_locked(0)) return error = "GPU busy", nullptr;
        { std::lock_guard<std::mutex> q(vk::queue_mutex(ctx_.device)); vkDeviceWaitIdle(ctx_.device); }
        clear_imports();
    }

    VkAndroidHardwareBufferFormatPropertiesANDROID fmt{VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_FORMAT_PROPERTIES_ANDROID};
    VkAndroidHardwareBufferPropertiesANDROID props{VK_STRUCTURE_TYPE_ANDROID_HARDWARE_BUFFER_PROPERTIES_ANDROID};
    props.pNext = &fmt;
    VF_CHECK(get_ahb_properties_(ctx_.device, buffer, &props), "vkGetAndroidHardwareBufferPropertiesANDROID");
    AHardwareBuffer_Desc desc{};
    AHardwareBuffer_describe(buffer, &desc);

    auto* im = new Imported();
    AHardwareBuffer_acquire(buffer);
    im->buffer = buffer;
    im->pipeline = &fp;
    // Guard frees Vulkan objects and the AHardwareBuffer reference on abort; cache entry only at the end:
    // otherwise a half-finished entry was bound
    struct Guard {
        Viewfinder* vf;
        Imported* im;
        ~Guard() {
            if (im) vf->release_import(im);
        }
    } guard{this, im};

    VkExternalFormatANDROID ext_fmt{VK_STRUCTURE_TYPE_EXTERNAL_FORMAT_ANDROID};
    ext_fmt.externalFormat = fp.external_format;
    VkExternalMemoryImageCreateInfo emici{VK_STRUCTURE_TYPE_EXTERNAL_MEMORY_IMAGE_CREATE_INFO};
    emici.pNext = &ext_fmt;
    emici.handleTypes = VK_EXTERNAL_MEMORY_HANDLE_TYPE_ANDROID_HARDWARE_BUFFER_BIT_ANDROID;
    VkImageCreateInfo ici{VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO};
    ici.pNext = &emici;
    ici.imageType = VK_IMAGE_TYPE_2D;
    ici.format = fp.format;
    ici.extent = {desc.width, desc.height, 1};
    ici.mipLevels = 1;
    ici.arrayLayers = 1;
    ici.samples = VK_SAMPLE_COUNT_1_BIT;
    ici.tiling = VK_IMAGE_TILING_OPTIMAL;
    ici.usage = VK_IMAGE_USAGE_SAMPLED_BIT;
    ici.sharingMode = VK_SHARING_MODE_EXCLUSIVE;
    ici.initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;
    VF_CHECK(vkCreateImage(ctx_.device, &ici, nullptr, &im->image), "vkCreateImage (camera buffer)");

    VkImportAndroidHardwareBufferInfoANDROID import_info{VK_STRUCTURE_TYPE_IMPORT_ANDROID_HARDWARE_BUFFER_INFO_ANDROID};
    import_info.buffer = buffer;
    VkMemoryDedicatedAllocateInfo dedicated{VK_STRUCTURE_TYPE_MEMORY_DEDICATED_ALLOCATE_INFO};
    dedicated.pNext = &import_info;
    dedicated.image = im->image;
    VkMemoryAllocateInfo mai{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};
    mai.pNext = &dedicated;
    mai.allocationSize = props.allocationSize;
    mai.memoryTypeIndex = 0;
    while (mai.memoryTypeIndex < 32 && !(props.memoryTypeBits & (1u << mai.memoryTypeIndex))) ++mai.memoryTypeIndex;
    VF_CHECK(vkAllocateMemory(ctx_.device, &mai, nullptr, &im->memory), "vkAllocateMemory (import)");
    VF_CHECK(vkBindImageMemory(ctx_.device, im->image, im->memory, 0), "vkBindImageMemory");

    VkSamplerYcbcrConversionInfo conv_info{VK_STRUCTURE_TYPE_SAMPLER_YCBCR_CONVERSION_INFO};
    conv_info.conversion = fp.conversion;
    VkImageViewCreateInfo ivci{VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO};
    ivci.pNext = fp.conversion ? &conv_info : nullptr;
    ivci.image = im->image;
    ivci.viewType = VK_IMAGE_VIEW_TYPE_2D;
    ivci.format = fp.format;
    ivci.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
    VF_CHECK(vkCreateImageView(ctx_.device, &ivci, nullptr, &im->view), "vkCreateImageView (camera buffer)");

    VkDescriptorSetAllocateInfo dsai{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO};
    dsai.descriptorPool = descriptor_pool_;
    dsai.descriptorSetCount = 1;
    dsai.pSetLayouts = &fp.set_layout;
    VF_CHECK(vkAllocateDescriptorSets(ctx_.device, &dsai, &im->set), "vkAllocateDescriptorSets");
    VkDescriptorImageInfo dii{VK_NULL_HANDLE, im->view, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
    VkWriteDescriptorSet wds{VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET};
    wds.dstSet = im->set;
    wds.dstBinding = 0;
    wds.descriptorCount = 1;
    wds.descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
    wds.pImageInfo = &dii;
    vkUpdateDescriptorSets(ctx_.device, 1, &wds, 0, nullptr);
    imports_.push_back(im);
    guard.im = nullptr;
    return im;
}

bool Viewfinder::frame(AHardwareBuffer* buffer, int64_t timestamp_ns, std::string& error) {
    trace::Scope trace("nlg.vf.frame");
    const auto t0 = std::chrono::steady_clock::now();
    std::lock_guard<std::mutex> lock(mutex_);
    struct PublishExposures {  // on every exit, before mutex_ is released
        Viewfinder* vf;
        ~PublishExposures() { vf->publish_exposures(); }
    } publish_exposures_at_exit{this};
    pace_.camera_frame(timestamp_ns, cam_requests_.load(std::memory_order_relaxed));  // pace of the camera (docs/38 §13)
    auto fail = [&](const std::string& what) {
        events_ |= kEvFailed;
        error = what;
        stats_.last_error = what;
        ++stats_.dropped;
        publish_stats();
        return false;
    };
    if (ctx_.lost) return fail(kDeviceLost);  // no swapchain work on a lost device (VF-02)
    if (!buffer) return fail("no camera buffer");
    // Previous image still on the GPU: do not submit a new one. Otherwise vkQueuePresentKHR waits without a time limit for the
    // previous image (BufferQueue throttles) and holds both locks in the process (hang of 2026-11-15).
    if (!wait_frame_locked(0)) {
        const auto now = std::chrono::steady_clock::now();
        if (!stuck_long_ && now - stuck_since_ > std::chrono::seconds(5)) {
            stuck_long_ = true;
            diag::gpu_note("Viewfinder: GPU not finished for over 5 s, images are being discarded");
        }
        return fail("GPU busy: previous frame not finished");
    }
    if (ctx_.lost) return fail(kDeviceLost);
    if (stuck_since_ != std::chrono::steady_clock::time_point{}) {
        const double s = std::chrono::duration<double>(std::chrono::steady_clock::now() - stuck_since_).count();
        diag::gpu_note("Viewfinder: GPU free again after %.1f s", s);
        stuck_since_ = {};
        stuck_long_ = false;
    }
    const int64_t steady_ns = std::chrono::duration_cast<std::chrono::nanoseconds>(
                                  std::chrono::steady_clock::now().time_since_epoch()).count();
    // Rebuild failed while surface and window are still valid: try again, at most once per second
    if (!swapchain_ && surface_ && swapchain_retry_.due(steady_ns)) {
        std::string swap_err;
        if (!create_swapchain(swap_err)) {
            swapchain_retry_.failed(steady_ns);
            return fail(swap_err);
        }
        swapchain_retry_.reset();
    }
    if (!swapchain_) return fail("no display surface");
    // Semaphore lost after a failed submit (creation failed there): create it again, otherwise no frame
    if (!acquired_) {
        VkSemaphoreCreateInfo semci{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
        if (vkCreateSemaphore(ctx_.device, &semci, nullptr, &acquired_) != VK_SUCCESS) {
            acquired_ = VK_NULL_HANDLE;
            return fail("vkCreateSemaphore");
        }
    }
    // New window size (SurfaceHolder.setFixedSize of the quality tiers): the Android loader scales the old buffers and
    // reports neither OUT_OF_DATE nor SUBOPTIMAL, so compare the size here (VF-01)
    if (window_ && (ANativeWindow_getWidth(window_) != window_w_ || ANativeWindow_getHeight(window_) != window_h_)) {
        std::string swap_err;
        if (!create_swapchain(swap_err)) return fail(swap_err);
        if (!swapchain_) return fail("no display surface");
    }
    // Depth of the scene to the film: the previous image is finished (wait_frame_locked), so the descriptor set of the film
    // may change; the upload is a short job of its own (≈ 400 kB at most twice per second)
    if (film_ && film_depth_generation_ != scene_depth_generation_) {
        std::string depth_err;
        const float* d = scene_depth_.empty() ? nullptr : scene_depth_.data();
        if (!film_->set_scene_depth(d, scene_depth_w_, scene_depth_h_, depth_err))
            LOGW("depth of the scene: %s", depth_err.c_str());
        film_depth_generation_ = scene_depth_generation_;
    }
    // Camera start (calib_reset): buffers of the closed camera out of the cache (no frame runs now), meter may try again
    if (camera_start_.load(std::memory_order_relaxed) && gpu_idle_locked() && camera_start_.exchange(false)) {
        clear_imports();
        meter_retry_.reset();
        light_ = {};
        plate_dim_.reset();
    }
    // Values of the main thread for this frame (own locks, docs/38 §13)
    const bool hq = hq_.load();
    if (extras_) extras_->set_hq(hq);
    if (fading_ && fading_->extras) fading_->extras->set_hq(hq);
    preview::FilmSettings settings;
    {
        std::lock_guard<std::mutex> s(settings_mutex_);
        settings = film_settings_;
    }

    AHardwareBuffer_Desc desc{};
    AHardwareBuffer_describe(buffer, &desc);
    stats_.buffer_width = static_cast<int>(desc.width);
    stats_.buffer_height = static_cast<int>(desc.height);

    std::string err;
    FormatPipeline* fp = pipeline_for(buffer, err);
    if (!fp) return fail(err);
    last_set_layout_ = fp->set_layout;  // for preparing the next film (set_film)
    // Ghost image in this image: make room for two imports now. Otherwise the second import emptied the
    // cache including the camera buffer whose set is still in cmd_ and continues to be used.
    if (film_ && multi_ && ghost_buffer_ && ghost_load_ && imports_.size() + 2 > kMaxImports) {
        if (!wait_frame_locked(0)) return fail("GPU busy");
        { std::lock_guard<std::mutex> q(vk::queue_mutex(ctx_.device)); vkDeviceWaitIdle(ctx_.device); }
        clear_imports();
    }
    Imported* im = import(buffer, *fp, err);
    if (!im) return fail(err);
    const bool use_film = film_ && film_pipeline_ready(*fp, err);
    if (!err.empty()) return fail(err);
    // If the film pipeline is currently being compiled (after rebaking, e.g. one frame from the cache), the previous
    // image stays instead of the dark raw image without film and without brightening; at most kFilmWaitNs, so the viewfinder
    // never freezes.
    if (film_ && !use_film && startup_done_) {
        const int64_t now = std::chrono::duration_cast<std::chrono::nanoseconds>(
                                std::chrono::steady_clock::now().time_since_epoch()).count();
        if (film_wait_ns_ == 0) film_wait_ns_ = now;
        if (now - film_wait_ns_ < kFilmWaitNs) {
            ++stats_.film_skipped;
            events_ |= kEvFilmWait;
            publish_stats();
            return true;
        }
    } else {
        film_wait_ns_ = 0;
    }

    // Crossfade (07 §6): progress by time (150 ms), but at most four frames, so even a slow
    // GPU shows intermediate images and the crossfade does not compute doubled longer than necessary.
    bool fade = false;
    float fade_alpha = 0.0f;
    if (fading_) {
        const int64_t now = std::chrono::duration_cast<std::chrono::nanoseconds>(
                                std::chrono::steady_clock::now().time_since_epoch()).count();
        const float p = std::max(float(now - fading_->start_ns) / 150e6f, float(fading_->frames + 1) / 4.0f);
        if (p >= 1.0f || !use_film) {
            clear_fading();  // over, or the film pipeline of the format is not yet compiled: without crossfade
        } else {
            fade_alpha = 1.0f - p * p * (3.0f - 2.0f * p);  // opacity of the previous film
            fade = true;
            events_ |= kEvCrossfade;
        }
    }

    if (!timing_) timing_ = std::make_unique<Timing>(ctx_);
    timing_->written = false;

    geometry_.buffer_width = static_cast<int>(desc.width);
    geometry_.buffer_height = static_cast<int>(desc.height);
    geometry_.screen_width = static_cast<int>(extent_.width);
    geometry_.screen_height = static_cast<int>(extent_.height);
    const Affine m = fill_transform(geometry_);
    const float push[8] = {m[0], m[1], m[2], 0.0f, m[3], m[4], m[5], 0.0f};

    vkResetCommandBuffer(cmd_, 0);
    VkCommandBufferBeginInfo cbbi{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
    cbbi.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
    vkBeginCommandBuffer(cmd_, &cbbi);
    if (timing_->pool) {
        vkCmdResetQueryPool(cmd_, timing_->pool, 0, Timing::kStamps);
        timing_->stamp(cmd_, 0);
    }
    // Take over the camera buffer from the foreign queue (camera HAL)
    VkImageMemoryBarrier acquire{VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER};
    acquire.srcAccessMask = 0;
    acquire.dstAccessMask = VK_ACCESS_SHADER_READ_BIT;
    acquire.oldLayout = VK_IMAGE_LAYOUT_UNDEFINED;
    acquire.newLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
    acquire.srcQueueFamilyIndex = ctx_.queue_family_foreign ? VK_QUEUE_FAMILY_FOREIGN_EXT : VK_QUEUE_FAMILY_EXTERNAL;
    acquire.dstQueueFamilyIndex = ctx_.queue_family;
    acquire.image = im->image;
    acquire.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
    vkCmdPipelineBarrier(cmd_, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, 0, 0, nullptr, 0,
                         nullptr, 1, &acquire);
    // Exposure meter (docs/22 §4): grid of the camera image; an error here does not stop the viewfinder
    if (!meter_ && meter_retry_.due(steady_ns)) meter_ = std::make_unique<FrameMeter>(ctx_);
    // Image for the depth estimation (bokeh or a module that reads the scene depth): only when the app asked for one (VF-04)
    const bool detect = detect_hz_ > 0.0 && detect_wanted_;
    if (detect) {
        detect_wanted_ = false;
        ++detect_n_;
    }
    bool metered = meter_ && meter_->record(cmd_, fp->set_layout, im->set, int(desc.width), int(desc.height), err, detect);
    if (meter_ && !metered) {  // record recorded nothing: the meter can go at once
        LOGW("meter: %s", err.c_str());
        err.clear();
        meter_.reset();
        meter_retry_.failed(steady_ns);
        // No frozen values: 0 = no meter value (the app meters itself), the lift starts again with the next value
        meter_value_.store(0.0, std::memory_order_relaxed);
        lift_.reset();
        lift_ts_ = 0;
        lift_need_.store(0.0, std::memory_order_relaxed);
        light_ = {};
        plate_dim_.reset();
    }
    timing_->stamp(cmd_, 1);
    // Camera exposure for this frame (docs/22 §6): the viewfinder shows the image of the camera auto mode, back-calculates its
    // compensation (HDR underexposure, docs/16 §3.2) and lifts it globally (DisplayLift), so viewfinder and photo
    // stay equally bright.
    bool exposure_exact = false;
    const FrameExposure fe = exposure_for(timestamp_ns, exposure_exact);
    const double comp_ev = fe.comp_ev;
    const double lift_ev = film_ ? lift_.shown(comp_ev) : 0.0;  // lift of this frame (from the preceding meter values)
    ++exposure_frames_;
    if (exposure_exact) ++exposure_exact_frames_;
    // Set the values of this image before the prepasses: they read last_settings() (bloom, halation, prescaling …)
    // and would otherwise see those of the previous image. After the prepasses update() follows once more (bound intermediate images).
    const float um_frame = 36000.0f / float(std::max(extent_.width, extent_.height));
    // Region of the format in the camera image (reference of the vignette, as in the photo)
    const develop::Rect fmt = develop::aspect_crop(int(desc.width), int(desc.height), frame_aspect_.load());
    const float frame_w = float(fmt.w) / float(std::max(desc.width, 1u));
    const float frame_h = float(fmt.h) / float(std::max(desc.height, 1u));
    auto shown_of = [&](preview::FilmSettings& s) {
        s.frame = static_cast<uint32_t>(stats_.frames);
        s.um_per_px = um_frame;
        s.frame_w = frame_w;
        s.frame_h = frame_h;
        s.out_to_in = m;
        // Viewfinder values of the modules (module.yaml viewfinder_set, e.g. no grain) and without HQ preview without_hq
        preview::FilmSettings v = preview::viewfinder_settings(s, hq);
        v.ev += float(lift_ev - comp_ev);
        return v;
    };
    preview::FilmSettings shown{}, fade_shown{};
    if (use_film) {
        shown = shown_of(settings);
        apply_plate(shown, timestamp_ns);
        film_->update(shown);
    }
    if (fade) {
        fade_shown = shown_of(fading_->settings);
        fading_->film->update(fade_shown);
    }
    // State before recording: if the image fails before the commands are submitted, it is restored
    // (record the ghost image anew or load it, recompute halation and prepasses surely in the next image)
    const preview::MultiExposure::Mark multi_mark = multi_ ? multi_->mark() : preview::MultiExposure::Mark{};
    const bool ghost_capture = ghost_capture_, ghost_clear = ghost_clear_, ghost_load = ghost_load_,
               ghost_used = ghost_used_;
    auto undo_recorded = [&] {
        extras_drawn_ = nullptr;
        if (extras_) extras_->invalidate();
        if (fading_ && fading_->extras) fading_->extras->invalidate();
#if NLG_BOKEH
        if (view_bokeh_) view_bokeh_->invalidate();  // a new depth was copied in the discarded commands (VF-10)
#endif
        if (multi_) multi_->rollback(multi_mark);
        ghost_capture_ = ghost_capture;
        ghost_clear_ = ghost_clear;
        ghost_load_ = ghost_load;
        ghost_used_ = ghost_used;
    };
    if (use_film && extras_) {  // light sources, halation …: small passes before the main pass (current frame)
        const float um = 36000.0f / float(std::max(extent_.width, extent_.height));
        // Create the bokeh part on first need; it belongs to the viewfinder, not the film (survives film changes and rebaking)
#if NLG_BOKEH
        if (bokeh_.on && !view_bokeh_) view_bokeh_ = std::make_unique<preview::ViewBokeh>(ctx_);
        extras_->set_view_bokeh(bokeh_.on ? &bokeh_ : nullptr, view_bokeh_.get());  // bokeh before the blocks (OPTIK slot)
#endif
        trace::Scope trace_extras("nlg.vf.extras");
        if (!extras_->prepare(extent_.width, extent_.height, um, err)) {
            vkEndCommandBuffer(cmd_);
            return fail(err);
        }
        // During a photo development (docs/38 §13) viewfinder and development share GPU, memory bandwidth and
        // power budget: the prepasses (halation, adjacency effects) then recompute only every kExtrasEveryDeveloping-th
        // image, in between the film reads their results from the previous image. Always anew after a film or
        // size change (intermediate images are then empty). Prepasses that replace the scene light (light sources,
        // bloom, bokeh) run in every image: an old result would show the old camera image (docs/49 VF-07).
        const bool fresh = extras_.get() != extras_drawn_ || extent_.width != extras_w_ || extent_.height != extras_h_ ||
                           fp->set_layout != extras_layout_;
        {
            const bool all = fresh || activity::developing() == 0 || ++extras_light_ % kExtrasEveryDeveloping == 0;
            if (!extras_->record(cmd_, fp->set_layout, im->set, push, err, !all)) {
                vkEndCommandBuffer(cmd_);
                undo_recorded();
                return fail(err);
            }
            extras_drawn_ = extras_.get();
            extras_w_ = extent_.width;
            extras_h_ = extent_.height;
            extras_layout_ = fp->set_layout;
        }
    }
    if (film_ && multi_) {  // Multiple exposure: capture or discard the ghost image, then bind
        if (ghost_clear_) multi_->release();  // also frees the target (about 21 MB)
        ghost_clear_ = false;
        if (ghost_buffer_ && ghost_load_) {  // ghost image from an image instead of the camera (docs/26 §4)
            FormatPipeline* gp = pipeline_for(ghost_buffer_, err);
            Imported* gi = gp ? import(ghost_buffer_, *gp, err) : nullptr;
            if (!gi || !multi_->prepare(extent_.width, extent_.height, err)) {
                vkEndCommandBuffer(cmd_);
                undo_recorded();
                return fail(err);
            }
            multi_->clear();
            if (!multi_->record_add(cmd_, gp->set_layout, gi->set, push, err)) {
                vkEndCommandBuffer(cmd_);
                undo_recorded();
                return fail(err);
            }
            ghost_load_ = false;
            ghost_used_ = true;
        } else if (ghost_capture_) {
            if (!multi_->prepare(extent_.width, extent_.height, err) ||
                !multi_->record_add(cmd_, fp->set_layout, im->set, push, err)) {
                vkEndCommandBuffer(cmd_);
                undo_recorded();
                return fail(err);
            }
            ghost_capture_ = false;
        } else if (multi_->count() > 0 && !multi_->prepare(extent_.width, extent_.height, err)) {
            // Target only while a ghost image exists; a new size scales it along (prepare)
            vkEndCommandBuffer(cmd_);
            undo_recorded();
            return fail(err);
        }
        multi_->bind();
    }
    if (fade && fading_->extras) {
        const float um = 36000.0f / float(std::max(extent_.width, extent_.height));
        if (!fading_->extras->prepare(extent_.width, extent_.height, um, err) ||
            !fading_->extras->record(cmd_, fp->set_layout, im->set, push, err)) {
            vkEndCommandBuffer(cmd_);
            undo_recorded();
            return fail(err);
        }
    }

    timing_->stamp(cmd_, 2);
    // Fetch the swapchain image only when nothing can fail anymore: a fetched but never presented image would stay
    // lying around (including the signal on acquired_), and after one or two errors the viewfinder would stand still.
    uint32_t index = 0;
    const auto t_image = std::chrono::steady_clock::now();
    VkResult r = vkAcquireNextImageKHR(ctx_.device, swapchain_, 1'000'000'000ull, acquired_, VK_NULL_HANDLE, &index);
    const double image_ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t_image).count();
    if (r != VK_SUCCESS && r != VK_SUBOPTIMAL_KHR) {
        vkEndCommandBuffer(cmd_);  // recorded but never submitted
        undo_recorded();           // prepasses and ghost image did not run: anew in the next image
        if (lost(r)) return fail(kDeviceLost);
        if (r == VK_ERROR_OUT_OF_DATE_KHR) {
            if (!create_swapchain(err)) return fail(err);
            return fail("swapchain recreated");
        }
        return fail("vkAcquireNextImageKHR: " + vk::result_string(r));
    }
    VkClearValue clear{};
    VkRenderPassBeginInfo rpbi{VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO};
    rpbi.renderPass = render_pass_;
    rpbi.framebuffer = framebuffers_[index];
    rpbi.renderArea = {{0, 0}, extent_};
    rpbi.clearValueCount = 1;
    rpbi.pClearValues = &clear;
    vkCmdBeginRenderPass(cmd_, &rpbi, VK_SUBPASS_CONTENTS_INLINE);
    VkViewport viewport{0.0f, 0.0f, float(extent_.width), float(extent_.height), 0.0f, 1.0f};
    VkRect2D scissor{{0, 0}, extent_};
    vkCmdSetViewport(cmd_, 0, 1, &viewport);
    vkCmdSetScissor(cmd_, 0, 1, &scissor);
    // At start do not show the unprocessed camera image: black until a film is set (or deliberately none) and
    // the own exposure has settled; after kStartupHoldNs the image in any case (film does not load or similar).
    bool hide = false;
    if (!startup_done_) {
        const int64_t now = std::chrono::duration_cast<std::chrono::nanoseconds>(
                                std::chrono::steady_clock::now().time_since_epoch()).count();
        if (startup_ns_ == 0) startup_ns_ = now;
        // Film pipeline is still being compiled in the background: black instead of the raw image for that long, at most kStartupFilmNs
        const bool film_wait = film_ && !use_film;
        startup_done_ = (film_requested_ && !film_wait) ||
                        now - startup_ns_ >= (film_wait ? kStartupFilmNs : kStartupHoldNs);
        hide = !startup_done_;
        if (hide) ++stats_.startup_hidden;
        else
            __android_log_print(ANDROID_LOG_INFO, LOG_TAG, "Start: %llu frames black, %lld ms, first frame %s",
                                static_cast<unsigned long long>(stats_.startup_hidden), (now - startup_ns_) / 1'000'000,
                                film_ ? "with film" : "without film");
    }
    if (use_film) calib_apply(timestamp_ns);  // camera calibration: advance the curve before the film draws
    const float extent_size[2] = {float(extent_.width), float(extent_.height)};
    if (use_film) {  // film preview: merged pass (docs/08 §4)
        film_->set_module_inputs("multi_exposure", "image_px", extent_size, 2);  // reference of the position of the ghost image
        film_->update(shown);
        VkDescriptorSet sets[2] = {im->set, film_->set()};
        // Crossfade: the previous film draws with the same pipeline, so the generic one (all modules)
        vkCmdBindPipeline(cmd_, VK_PIPELINE_BIND_POINT_GRAPHICS,
                          fade ? fp->film_pipeline : film_pipeline_for(*fp, film_->modules_on()));
        vkCmdBindDescriptorSets(cmd_, VK_PIPELINE_BIND_POINT_GRAPHICS, fp->film_layout, 0, 2, sets, 0, nullptr);
        vkCmdPushConstants(cmd_, fp->film_layout, VK_SHADER_STAGE_VERTEX_BIT, 0, sizeof(push), push);
        const float opaque[4] = {1.0f, 1.0f, 1.0f, 1.0f};  // pipeline with blend constant: fully opaque here
        vkCmdSetBlendConstants(cmd_, opaque);
    } else {
        vkCmdBindPipeline(cmd_, VK_PIPELINE_BIND_POINT_GRAPHICS, fp->pipeline);
        vkCmdBindDescriptorSets(cmd_, VK_PIPELINE_BIND_POINT_GRAPHICS, fp->layout, 0, 1, &im->set, 0, nullptr);
        vkCmdPushConstants(cmd_, fp->layout, VK_SHADER_STAGE_VERTEX_BIT, 0, sizeof(push), push);
    }
    if (!hide) vkCmdDraw(cmd_, 3, 1, 0, 0);
    if (fade) {  // lay the previous film over it
        fading_->film->set_module_inputs("multi_exposure", "image_px", extent_size, 2);
        fading_->film->update(fade_shown);
        // same pipeline as the new film (bound including set 0 and push constants): only swap set 1
        const VkDescriptorSet set = fading_->film->set();
        const float constants[4] = {fade_alpha, fade_alpha, fade_alpha, fade_alpha};
        vkCmdBindDescriptorSets(cmd_, VK_PIPELINE_BIND_POINT_GRAPHICS, fp->film_layout, 1, 1, &set, 0, nullptr);
        vkCmdSetBlendConstants(cmd_, constants);
        vkCmdDraw(cmd_, 3, 1, 0, 0);
        ++fading_->frames;
        ++stats_.crossfade_frames;
    }
    vkCmdEndRenderPass(cmd_);
    timing_->stamp(cmd_, 3);
    timing_->written = timing_->pool != VK_NULL_HANDLE;
    vkEndCommandBuffer(cmd_);

    VkPipelineStageFlags wait_stage = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
    VkSubmitInfo si{VK_STRUCTURE_TYPE_SUBMIT_INFO};
    si.waitSemaphoreCount = 1;
    si.pWaitSemaphores = &acquired_;
    si.pWaitDstStageMask = &wait_stage;
    si.commandBufferCount = 1;
    si.pCommandBuffers = &cmd_;
    si.signalSemaphoreCount = 1;
    si.pSignalSemaphores = &rendered_;
    vkResetFences(ctx_.device, 1, &fence_);
    {
        std::lock_guard<std::mutex> q(vk::queue_mutex(ctx_.device));
        r = vkQueueSubmit(ctx_.queue, 1, &si, fence_);
    }
    if (r != VK_SUCCESS) {
        diag::gpu_note("Viewfinder: vkQueueSubmit %s", vk::result_string(r).c_str());
        if (lost(r)) {
            undo_recorded();
            return fail(kDeviceLost);
        }
        // The acquired image and the signal on acquired_ would otherwise stay stuck: recreate swapchain and semaphore
        std::string swap_err;
        create_swapchain(swap_err);
        if (acquired_) vkDestroySemaphore(ctx_.device, acquired_, nullptr);
        acquired_ = VK_NULL_HANDLE;
        VkSemaphoreCreateInfo semci{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
        if (vkCreateSemaphore(ctx_.device, &semci, nullptr, &acquired_) != VK_SUCCESS)
            acquired_ = VK_NULL_HANDLE;  // the next frame() tries again
        undo_recorded();
        return fail("vkQueueSubmit: " + vk::result_string(r));
    }
    in_flight_ = true;

    VkPresentInfoKHR pi{VK_STRUCTURE_TYPE_PRESENT_INFO_KHR};
    pi.waitSemaphoreCount = 1;
    pi.pWaitSemaphores = &rendered_;
    pi.swapchainCount = 1;
    pi.pSwapchains = &swapchain_;
    pi.pImageIndices = &index;
    {
        std::lock_guard<std::mutex> q(vk::queue_mutex(ctx_.device));
        r = vkQueuePresentKHR(ctx_.queue, &pi);
    }
    // Buffer goes back to the camera after this call: wait until the GPU has read it.
    const auto t_gpu = std::chrono::steady_clock::now();
    VkResult fr;
    {
        trace::Scope trace_fence("nlg.vf.fence");
        fr = vkWaitForFences(ctx_.device, 1, &fence_, VK_TRUE, 1'000'000'000ull);
    }
    if (fr == VK_SUCCESS) {
        in_flight_ = false;
    } else if (lost(fr)) {
        in_flight_ = false;
        diag::gpu_note("Viewfinder: Vulkan device lost");
        return fail(kDeviceLost);
    } else {
        stuck_since_ = t_gpu;
        diag::gpu_note("Viewfinder: image not finished on the GPU after 1 s (%s); display %s, image %ux%u, film %s, "
                       "bokeh %s, crossfade %s, ghost image %s",
                       vk::result_string(fr).c_str(), vk::result_string(r).c_str(), desc.width, desc.height,
                       film_ ? "on" : "off", bokeh_.on ? "on" : "off", fading_ ? "on" : "off",
                       ghost_used_ ? "on" : "off");
        return fail("GPU timeout");
    }
    {
        const auto t_done = std::chrono::steady_clock::now();
        const double gpu_wait_ms = std::chrono::duration<double, std::milli>(t_done - t_gpu).count();
        Timing& tm = *timing_;
        tm.cpu_record += std::chrono::duration<double, std::milli>(t_gpu - t0).count() - image_ms;
        tm.wait_image += image_ms;
        tm.wait_gpu += gpu_wait_ms;
        ++tm.frames;
        uint64_t ticks[Timing::kStamps] = {};
        if (tm.written && vkGetQueryPoolResults(ctx_.device, tm.pool, 0, Timing::kStamps, sizeof ticks, ticks,
                                                sizeof(uint64_t), VK_QUERY_RESULT_64_BIT) == VK_SUCCESS) {
            auto span = [&](int a, int b) { return double((ticks[b] - ticks[a]) & tm.mask) * tm.ms_per_tick; };
            tm.gpu_meter += span(0, 1);
            tm.gpu_pre += span(1, 2);
            tm.gpu_film += span(2, 3);
            auto average = [&](double& avg, double v) { avg = tm.gpu_frames == 0 && avg == 0.0 ? v : avg * 0.95 + v * 0.05; };
            average(stats_.gpu_meter_ms, span(0, 1));
            average(stats_.gpu_pre_ms, span(1, 2));
            average(stats_.gpu_film_ms, span(2, 3));
            ++tm.gpu_frames;
        }
    }
    if (ghost_used_) {  // free the buffer of the ghost image; imports anew so no pointer is reused
        clear_imports();
        if (ghost_buffer_) AHardwareBuffer_release(ghost_buffer_);
        ghost_buffer_ = nullptr;
        ghost_used_ = false;
    }
    if (metered && meter_) {
        const double v = meter_->read();
        calib_store(timestamp_ns);  // remember the grid of this frame for the camera calibration
        if (v > 0.0) {
            const double scene = v * std::exp2(film_ ? -comp_ev : 0.0);  // without correction of the camera
            // Photo with the full lift (ev()), not the one limited in the viewfinder (shown()): the limit is for the
            // noise of the 8-bit viewfinder image; the photo is made from raw frames, with HDR from many averaged
            meter_value_.store(scene * std::exp2(film_ ? lift_.ev() : 0.0), std::memory_order_relaxed);
            const double dt = lift_ts_ > 0 ? double(timestamp_ns - lift_ts_) * 1e-9 : 0.0;
            lift_ts_ = timestamp_ns;
            if (film_) lift_.update(scene, dt);
            lift_need_.store(lift_.need(), std::memory_order_relaxed);
            store_light();
            light_ev_ = PlateDim::light_ev(comp_ev, lift_.need());
        }
    }
    if (lost(r)) return fail(kDeviceLost);
    if (r == VK_ERROR_OUT_OF_DATE_KHR || (r == VK_SUBOPTIMAL_KHR && !transform_mismatch_)) {
        create_swapchain(err);
    } else if (r != VK_SUCCESS && r != VK_SUBOPTIMAL_KHR) {
        return fail("vkQueuePresentKHR: " + vk::result_string(r));
    }

    const double ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
    ++stats_.frames;
    stats_.last_ms = ms;
    stats_.mean_ms = stats_.frames == 1 ? ms : stats_.mean_ms * 0.95 + ms * 0.05;
    if (timing_) {  // p50 and p95 over the last frames (docs/32 §3)
        Timing& tm = *timing_;
        tm.recent[tm.recent_n++ % tm.recent.size()] = ms;
        const size_t n = std::min(tm.recent_n, tm.recent.size());
        std::array<double, 256> sorted = tm.recent;
        std::sort(sorted.begin(), sorted.begin() + n);
        stats_.p50_ms = sorted[n / 2];
        stats_.p95_ms = sorted[std::min(n - 1, n * 95 / 100)];
    }
    if (ms > 50.0) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, "Long frame: %.1f ms", ms);
    {  // Stutter (docs/38 §13): gap to the previous displayed image, not only the duration of this call
        const int64_t now_ns = std::chrono::duration_cast<std::chrono::nanoseconds>(
                                   std::chrono::steady_clock::now().time_since_epoch()).count();
        const uint32_t develop = activity::take_seen();
        const uint64_t dropped = cam_dropped_.load(std::memory_order_relaxed);
        const uint64_t requests = cam_requests_.load(std::memory_order_relaxed);
        // Late (quality control, docs/38 §13): gap over 1.5 camera intervals (a camera image is missing in the
        // display) or the viewfinder does not keep the camera's pace in the last window (PaceMeter, e.g. 40 ms per image
        // at 33.3 ms interval). A fixed 30 ms counted almost every image as slow at 30 fps. No verdict after a
        // swap of the repeating request and at low load of the viewfinder (PaceMeter::late).
        pace_.presented(now_ns, ms);
        if (last_present_ns_ > 0 &&
            pace_.late(double(now_ns - last_present_ns_) * 1e-6, stats_.fps > 0.0 ? 1e3 / stats_.fps : 0.0))
            ++stats_.late_frames;
        if (last_present_ns_ > 0 && double(now_ns - last_present_ns_) * 1e-6 > kGapLogMs &&
            gap_throttle_.allow(now_ns)) {
            GapInfo g;
            g.gap_ms = double(now_ns - last_present_ns_) * 1e-6;
            g.frame_ms = ms;
            g.camera_gap_ms = last_present_ts_ > 0 ? double(timestamp_ns - last_present_ts_) * 1e-6 : 0.0;
            g.develop = develop;
            g.events = events_;
            g.requests = requests - std::min(requests, seen_requests_);
            g.dropped = dropped - std::min(dropped, seen_dropped_);
            g.suppressed = gap_throttle_.take_suppressed();
            __android_log_print(ANDROID_LOG_INFO, LOG_TAG, "%s", describe_gap(g).c_str());
        }
        activity::viewfinder_presented();  // signal "viewfinder active" for the development
        last_present_ns_ = now_ns;
        last_present_ts_ = timestamp_ns;
        seen_dropped_ = dropped;
        seen_requests_ = requests;
        events_ = 0;
    }
    {
        Timing& tm = *timing_;
        double& win_max = tm.win_max;
        double& win_sum = tm.win_sum;
        int& win_n = tm.win_n;
        int& win_over = tm.win_over;
        auto& win_start = tm.win_start;
        win_max = std::max(win_max, ms);
        win_sum += ms;
        ++win_n;
        if (ms > 30.0) {
            ++win_over;
            ++stats_.slow_frames;
        }
        const auto now = std::chrono::steady_clock::now();
        if (now - win_start > std::chrono::seconds(5)) {
            __android_log_print(ANDROID_LOG_INFO, LOG_TAG,
                                "Frames 5 s: %d, mean %.1f ms, max %.1f ms, over 30 ms: %d, %.1f fps, exposure for "
                                "frame %u of %u, detect images %d",
                                win_n, win_sum / win_n, win_max, win_over, stats_.fps, exposure_exact_frames_,
                                exposure_frames_, detect_n_);
            exposure_frames_ = exposure_exact_frames_ = 0;
            detect_n_ = 0;
            if (tm.frames > 0) {
                const double n = double(tm.frames), g = double(std::max(tm.gpu_frames, 1));
                __android_log_print(ANDROID_LOG_INFO, LOG_TAG,
                                    "Time per frame: CPU %.1f ms, waiting for frame %.1f ms, waiting for GPU %.1f ms; GPU "
                                    "meter grid %.1f ms, prepasses %.1f ms, film %.1f ms%s",
                                    tm.cpu_record / n, tm.wait_image / n, tm.wait_gpu / n, tm.gpu_meter / g,
                                    tm.gpu_pre / g, tm.gpu_film / g, tm.gpu_frames ? "" : " (no GPU timestamps)");
            }
            tm.cpu_record = tm.wait_image = tm.wait_gpu = tm.gpu_meter = tm.gpu_pre = tm.gpu_film = 0.0;
            tm.frames = tm.gpu_frames = 0;
            win_max = win_sum = 0.0;
            win_n = win_over = 0;
            win_start = now;
        }
    }
    if (last_timestamp_ > 0 && timestamp_ns - last_timestamp_ > 50'000'000)
        __android_log_print(ANDROID_LOG_INFO, LOG_TAG, "Gap between camera images: %.1f ms",
                            double(timestamp_ns - last_timestamp_) / 1e6);
    if (last_timestamp_ > 0 && timestamp_ns > last_timestamp_) {
        const double inst = 1e9 / double(timestamp_ns - last_timestamp_);
        stats_.fps = stats_.fps == 0.0 ? inst : stats_.fps * 0.9 + inst * 0.1;
    }
    last_timestamp_ = timestamp_ns;
    publish_stats();
    return true;
}

double Viewfinder::meter() const { return meter_value_.load(std::memory_order_relaxed); }

double Viewfinder::lift_need() const { return lift_need_.load(std::memory_order_relaxed); }

void Viewfinder::set_frame_exposure(int64_t timestamp_ns, double exposure, double comp_ev) {
    std::lock_guard<std::mutex> lock(exposures_mutex_);  // Own lock so the camera thread does not wait for frame().
    frame_exposures_.add({timestamp_ns, exposure, std::isfinite(comp_ev) ? comp_ev : 0.0});
}

preview::ModuleInputs Viewfinder::film_module_inputs(int module) const {
    std::lock_guard<std::mutex> lock(mutex_);
    return film_ ? film_->module_inputs(module) : preview::ModuleInputs{};
}

bool Viewfinder::set_module_inputs(const char* module, const char* input, const float* v, int n) {
    std::lock_guard<std::mutex> lock(mutex_);
    if (!module_inputs_.set(module, input, v, n)) return false;
    if (film_) film_->set_module_inputs(module, input, v, n);
    if (fading_ && fading_->film) fading_->film->set_module_inputs(module, input, v, n);
    return true;
}

#if NLG_BOKEH
void Viewfinder::set_bokeh(preview::ViewBokehParams params) {
    std::lock_guard<std::mutex> lock(mutex_);
    // The counting stays in the engine: ViewBokeh reloads only on a new generation (new depth, different lens)
    const uint32_t generation = bokeh_.generation + 1;
    bokeh_ = std::move(params);  // take over the depth without a further copy
    bokeh_.generation = generation;
}
#endif

void Viewfinder::set_scene_depth(std::vector<float> depth, int width, int height) {
    std::lock_guard<std::mutex> lock(mutex_);
    const bool ok = width > 0 && height > 0 && depth.size() == size_t(width) * size_t(height);
    if (!ok && scene_depth_.empty()) return;  // still none
    scene_depth_ = ok ? std::move(depth) : std::vector<float>{};
    scene_depth_w_ = ok ? width : 0;
    scene_depth_h_ = ok ? height : 0;
    ++scene_depth_generation_;
}

// Without mutex_ (docs/38 §13): frame() gives the value to the prepasses at its start
void Viewfinder::set_hq_preview(bool on) {
    if (hq_.exchange(on) == on) return;
    __android_log_print(ANDROID_LOG_INFO, LOG_TAG, "HQ preview %s", on ? "on" : "off");
}

void Viewfinder::set_frame_aspect(double aspect) { frame_aspect_ = aspect > 0.0 ? aspect : 0.0; }

void Viewfinder::set_detect_rate(double detect_hz) {
    std::lock_guard<std::mutex> lock(mutex_);
    detect_hz_ = std::max(0.0, detect_hz);
}

bool Viewfinder::take_detect_frame(std::vector<uint8_t>& rgb, int& w, int& h) {
    std::lock_guard<std::mutex> lock(mutex_);
    const bool taken = meter_ && meter_->take_detect(rgb, w, h);
    detect_wanted_ = !taken;  // none ready: draw one in the next frame; taken: none until the app asks again
    return taken;
}

// Camera calibration: raw grid (camera RGB) → linear sRGB D65 like the development, then comparison with the grid of the
// viewfinder of the same timestamp. Runs on a background thread; if the timestamp belongs to no remembered frame
// (too old) or the grid has a different size, the measurement is discarded.
void Viewfinder::calib_raw(int64_t timestamp_ns, const float* camera_rgb, int w, int h, const double cm1[9],
                           const double cm2[9], const double cc1[9], const double cc2[9], int illuminant1,
                           int illuminant2, const double neutral[3]) {
    if (!camera_rgb || !cm1 || !neutral || w <= 0 || h <= 0) return;
    // DNG-Tags: ColorMatrix1/2 (50721/50722), CameraCalibration1/2 (50723/50724), Illuminants (50778/50779)
    std::map<int, std::vector<double>> tags;
    tags[50721].assign(cm1, cm1 + 9);
    if (cm2) tags[50722].assign(cm2, cm2 + 9);
    if (cc1) tags[50723].assign(cc1, cc1 + 9);
    if (cc2) tags[50724].assign(cc2, cc2 + 9);
    tags[50778] = {double(illuminant1)};
    tags[50779] = {double(illuminant2)};
    const std::array<double, 3> n{neutral[0], neutral[1], neutral[2]};
    develop::Mat3 to_xyz;
    double cct = 0.0;
    std::string err;
    if (!(n[0] > 0 && n[1] > 0 && n[2] > 0) || !develop::camera_to_xyz(tags, n, to_xyz, cct, err)) return;
    const CameraCalib::Mat3 m = CameraCalib::camera_to_srgb(to_xyz, n);
    std::vector<float> srgb(size_t(w) * h * 3);
    for (size_t i = 0, cells = size_t(w) * h; i < cells; ++i)
        for (int r = 0; r < 3; ++r)
            srgb[i * 3 + r] = float(m[r][0] * camera_rgb[i * 3] + m[r][1] * camera_rgb[i * 3 + 1] + m[r][2] * camera_rgb[i * 3 + 2]);
    std::lock_guard<std::mutex> lock(calib_mutex_);
    calib_on_ = true;  // from now on remember viewfinder grids (calib_store)
    if (w != calib_w_ || h != calib_h_) return;
    for (const auto& [ts, view] : calib_hist_) {
        if (ts != timestamp_ns) continue;
        if (calib_.add(view, srgb, w, h)) {
            const auto t = calib_.target();
            __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG,
                                "camera calibration (log2 R/G/B per EV from %.0f): %s", double(CameraCalib::kLo), [&] {
                                    std::string out;
                                    char buf[48];
                                    for (const auto& b : t) {
                                        std::snprintf(buf, sizeof buf, " %+.2f/%+.2f/%+.2f", b[0], b[1], b[2]);
                                        out += buf;
                                    }
                                    return out;
                                }().c_str());
        }
        return;
    }
}

// Camera start: discard measurement and remembered grids. The next frame releases the imported buffers of the
// previous camera and lets a failed meter try again (camera_start_; here without mutex_).
void Viewfinder::calib_reset() {
    camera_start_.store(true, std::memory_order_relaxed);
    std::lock_guard<std::mutex> lock(calib_mutex_);
    calib_.reset();
    calib_hist_.clear();
    calib_frame_ts_ = 0;
}

// Remembers the grid of the metering target with timestamp (at most 32 frames) as long as the calibration is running.
void Viewfinder::calib_store(int64_t timestamp_ns) {
    std::lock_guard<std::mutex> lock(calib_mutex_);
    if (!calib_on_ || meter_->rgb_grid().empty()) return;
    calib_w_ = meter_->grid_w();
    calib_h_ = meter_->grid_h();
    calib_hist_.emplace_back(timestamp_ns, meter_->rgb_grid());
    if (calib_hist_.size() > 32) calib_hist_.pop_front();
}

// Advances the curve by the time since the last frame (at most 0.5 s) and gives it to the films (also the
// fading one). If kApply is off, the film stays unchanged.
void Viewfinder::calib_apply(int64_t timestamp_ns) {
    std::lock_guard<std::mutex> lock(calib_mutex_);
    const double dt = calib_frame_ts_ > 0 ? std::clamp(double(timestamp_ns - calib_frame_ts_) * 1e-9, 0.0, 0.5) : 0.0;
    calib_frame_ts_ = timestamp_ns;
    calib_.step(dt);
    const float(*lut)[3] = CameraCalib::kApply && calib_.active() ? reinterpret_cast<const float(*)[3]>(calib_.applied().data()) : nullptr;
    if (film_) film_->set_camera_correction(lut, CameraCalib::kLo, CameraCalib::kStep);
    if (fading_ && fading_->film) fading_->film->set_camera_correction(lut, CameraCalib::kLo, CameraCalib::kStep);
}

// Grid of the metered frame like the film sees it: with the camera calibration (cam_corr in scene_xyz, film_common.glsl)
void Viewfinder::store_light() {
    light_ = {meter_->rgb_grid(), meter_->grid_w(), meter_->grid_h()};
    std::lock_guard<std::mutex> lock(calib_mutex_);
    if (!CameraCalib::kApply || !calib_.active()) return;
    const CameraCalib::Lut& lut = calib_.applied();
    for (size_t k = 0; k + 2 < light_.rgb.size(); k += 3) {
        float* c = &light_.rgb[k];
        const float y = std::max(0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2], 1e-6f);
        const float tr = (std::log2(y) - CameraCalib::kLo) / CameraCalib::kStep;
        const float t = std::clamp(tr, 0.0f, float(CameraCalib::kBins - 1));
        const int i = int(t), j = std::min(i + 1, CameraCalib::kBins - 1);
        const float fade = std::clamp(1.0f + tr, 0.0f, 1.0f);
        for (int r = 0; r < 3; ++r) c[r] *= std::exp2(fade * (lut[i][r] + (lut[j][r] - lut[i][r]) * (t - float(i))));
    }
}

// The plate exposes longer in low light like in the photo (develop::set_plate_light), smoothed over time. The fading film
// keeps its last value.
void Viewfinder::apply_plate(const preview::FilmSettings& s, int64_t timestamp_ns) {
    const develop::PlateUse use = develop::plate_use(s);
    if (use.on && !light_.rgb.empty())
        plate_dim_.update(develop::plate_dim_ev(light_, use.w) - light_ev_,
                          plate_ts_ > 0 ? double(timestamp_ns - plate_ts_) * 1e-9 : 0.0);
    else
        plate_dim_.reset();
    plate_ts_ = timestamp_ns;
    develop::set_plate_dim(*film_, use, plate_dim_.ev());
}

// Exposure for the timestamp; if it is missing (result comes after the image), the newest older one or the newest.
FrameExposure Viewfinder::exposure_for(int64_t timestamp_ns, bool& exact) const {
    std::lock_guard<std::mutex> lock(exposures_mutex_);
    return frame_exposures_.find(timestamp_ns, exact);
}

bool Viewfinder::set_film(const preview::PreviewTables* tables, std::string& error) {
    std::unique_ptr<preview::FilmPass> pass;
    std::unique_ptr<preview::FilmExtras> extras;
    if (tables) {
        pass = std::make_unique<preview::FilmPass>(ctx_);
        if (!pass->create(*tables, error)) return false;
        extras = std::make_unique<preview::FilmExtras>(ctx_, *pass);
        extras->set_viewfinder(true);  // halation at ¼ of the pixels, every second frame (docs/32 §4.5)
        // Already prepare with the viewfinder values like every image (viewfinder_settings): no grain, without HQ preview
        // also without halation and adjacency effects, otherwise the first image would draw them
        const bool hq = hq_;
        extras->set_hq(hq);
        pass->update(preview::viewfinder_settings(pass->defaults(), hq));
        prepare_extras(*extras);
    }
    const auto tw = std::chrono::steady_clock::now();
    std::lock_guard<std::mutex> lock(mutex_);
    const auto tl = std::chrono::steady_clock::now();
    struct Report {
        std::chrono::steady_clock::time_point wait, locked;
        ~Report() {
            const auto end = std::chrono::steady_clock::now();
            __android_log_print(ANDROID_LOG_INFO, LOG_TAG, "Film change: %.1f ms under lock (waiting for lock %.1f ms)",
                std::chrono::duration<double, std::milli>(end - locked).count(),
                std::chrono::duration<double, std::milli>(locked - wait).count());
        }
    } report{tw, tl};
    film_requested_ = true;  // also without tables: preview off shows the raw image
    // If the GPU is still hanging, the command buffer keeps reading the old films: deliberately leak instead of destroying
    if (!gpu_idle_locked()) {
        diag::gpu_note("Viewfinder: GPU not finished during film change; previous film is abandoned");
        (void)fading_.release();
        (void)extras_.release();
        (void)film_.release();
    }
    // Film pipelines of the formats and a running job stay: they do not depend on the film (shared set layout)
    clear_fading();
    if (film_ && swapchain_) {  // keep the previous film for the crossfade
        fading_ = std::make_unique<Fading>();
        fading_->film = std::move(film_);
        // The ghost image now belongs to the new film (multi_->set_film); its target can be created anew
        preview::bind_multi_exposure(*fading_->film, VK_NULL_HANDLE, 0, false);
        fading_->extras = std::move(extras_);
        // The old film crossfades without bokeh: view_bokeh_ belongs to the viewfinder and is reused by the new film
        // (two films must not write into the same target and the same intermediate images)
        if (fading_->extras) fading_->extras->set_view_bokeh(nullptr, nullptr);
        std::lock_guard<std::mutex> s(settings_mutex_);
        fading_->settings = film_settings_;
        fading_->start_ns = std::chrono::duration_cast<std::chrono::nanoseconds>(
                                std::chrono::steady_clock::now().time_since_epoch()).count();
    }
    extras_.reset();
    film_.reset();
#if NLG_BOKEH
    // Scene light and target of the old film are gone or are crossfaded without bokeh: have the references rebound
    if (view_bokeh_) view_bokeh_->forget_views();
#endif
    stats_.film_active = false;
    for (FormatPipeline* fp : pipelines_) fp->film_failed = false;  // new film: failed film pipelines may try again
    if (!pass) {
        publish_stats();
        return true;
    }
    {
        std::lock_guard<std::mutex> s(settings_mutex_);
        film_settings_ = pass->defaults();
        film_settings_.camera_input = true;
        // Swapchain in UNORM: the shader encodes sRGB itself; with an sRGB format the hardware does that.
        film_settings_.encode_srgb =
            surface_format_ != VK_FORMAT_R8G8B8A8_SRGB && surface_format_ != VK_FORMAT_B8G8R8A8_SRGB;
    }
    film_ = std::move(pass);
    film_depth_generation_ = scene_depth_generation_ - 1;  // give the depth of the scene to the new film in the next image
    if (!film_set_layout_) film_set_layout_ = film_->shared_layout();  // stays until the end of the viewfinder
    module_inputs_.apply(*film_);  // weighting and position stay across film changes (docs/26)
    extras_ = std::move(extras);
    if (extras_) extras_->set_hq(hq_);  // set_hq_preview may have run between preparation and lock
    events_ |= kEvNewExtras;
    extras_drawn_ = nullptr;  // draw new prepasses surely in the next image
    if (multi_) multi_->set_film(*film_);
    else multi_ = std::make_unique<preview::MultiExposure>(ctx_, *film_);
    publish_exposures();
    stats_.film_active = true;
    ++stats_.film_changes;
    publish_stats();
    return true;
}

// Rebaking without stutter (docs/38 §13): intermediate images, shader modules, render passes and the pipelines of the prepasses
// of the new film are created here, outside the viewfinder's lock, for the current surface size and the current
// camera format. frame() finds them ready; only for a different size does prepare create anew there. An error here
// is not an error of the film change: frame() then tries itself as before.
void Viewfinder::prepare_extras(preview::FilmExtras& extras) {
    trace::Scope trace("nlg.vf.prepare_film");
    uint32_t w = 0, h = 0;
    VkDescriptorSetLayout set0 = VK_NULL_HANDLE;
    uint64_t gen = 0;
    {
        std::lock_guard<std::mutex> lock(mutex_);
        w = extent_.width;
        h = extent_.height;
        set0 = last_set_layout_;
        gen = pipelines_gen_;
    }
    if (w == 0 || h == 0) return;
    std::string err;
    const float um = 36000.0f / float(std::max(w, h));  // like in frame()
    if (!extras.prepare(w, h, um, err)) return;
    if (!set0) return;
    std::lock_guard<std::mutex> warm(warm_mutex_);  // set0 stays valid as long as clear_pipelines has not run
    if (pipelines_gen_ == gen) extras.warm(set0, err);
}

void Viewfinder::set_film_settings(const preview::FilmSettings& s) {
    std::lock_guard<std::mutex> lock(settings_mutex_);
    const bool camera = film_settings_.camera_input, encode = film_settings_.encode_srgb;
    film_settings_ = s;
    film_settings_.camera_input = camera;
    film_settings_.encode_srgb = encode;
}

preview::FilmSettings Viewfinder::film_settings() const {
    std::lock_guard<std::mutex> lock(settings_mutex_);
    return film_settings_;
}

void Viewfinder::set_ghost(AHardwareBuffer* buffer) {
    std::lock_guard<std::mutex> lock(mutex_);
    // Always release the old reference, even if the ghost image was already loaded (ghost_used_ after an
    // aborted image): the import in the cache holds its own reference (import()), so the GPU reads nothing freed
    if (ghost_buffer_) AHardwareBuffer_release(ghost_buffer_);
    ghost_buffer_ = buffer;
    if (buffer) AHardwareBuffer_acquire(buffer);
    ghost_load_ = buffer != nullptr;
    ghost_capture_ = false;
    publish_exposures();
}

void Viewfinder::capture_exposure() {
    std::lock_guard<std::mutex> lock(mutex_);
    ghost_capture_ = true;
    publish_exposures();
}

void Viewfinder::clear_exposures() {
    std::lock_guard<std::mutex> lock(mutex_);
    ghost_clear_ = true;
    ghost_capture_ = false;
    publish_exposures();
}

void Viewfinder::note_camera(uint64_t dropped, uint64_t requests) {
    cam_dropped_.store(dropped, std::memory_order_relaxed);
    cam_requests_.store(requests, std::memory_order_relaxed);
}

int Viewfinder::exposure_count() const { return exposure_count_.load(std::memory_order_relaxed); }

void Viewfinder::publish_exposures() {
    exposure_count_.store(multi_ && !ghost_clear_ ? multi_->count() + (ghost_capture_ ? 1 : 0) : 0,
                          std::memory_order_relaxed);
}

}  // namespace nlg::viewfinder
