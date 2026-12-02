// Small helpers for buffers, images (2D, 3D, 2D array) and uploading via a staging buffer.
#pragma once

#include <vulkan/vulkan.h>

#include <cstdint>
#include <functional>
#include <string>

#include "vk/context.h"

namespace nlg::vk {

struct Buffer {
    VkBuffer buffer = VK_NULL_HANDLE;
    VkDeviceMemory memory = VK_NULL_HANDLE;
    VkDeviceSize size = 0;
    void* mapped = nullptr;  // permanently mapped for host-visible memory
    bool coherent = true;    // false: invalidate_for_host before reading
};

struct Image {
    VkImage image = VK_NULL_HANDLE;
    VkDeviceMemory memory = VK_NULL_HANDLE;
    VkImageView view = VK_NULL_HANDLE;
    VkFormat format = VK_FORMAT_UNDEFINED;
    uint32_t width = 0, height = 0, depth = 1, layers = 1;
};

enum class ImageKind { Tex2D, Tex3D, Tex2DArray };

// Host-visible, coherent buffer (uniform values, staging, readback).
// readback = true: cached memory if available (the CPU reads a lot; uncached is slow on Android).
bool create_host_buffer(const Context& ctx, VkDeviceSize size, VkBufferUsageFlags usage, Buffer& out, std::string& error,
                        bool readback = false);
// After waiting for the GPU: make non-coherent memory valid for the CPU.
void invalidate_for_host(const Context& ctx, const Buffer& b);
void destroy_buffer(const Context& ctx, Buffer& b);

// Image in device memory; usage adds SAMPLED/TRANSFER_DST as needed.
bool create_image(const Context& ctx, ImageKind kind, VkFormat format, uint32_t w, uint32_t h, uint32_t d_or_layers,
                  VkImageUsageFlags usage, Image& out, std::string& error);
void destroy_image(const Context& ctx, Image& im);

// One-time commands (upload, readback) with their own command pool, synchronous.
class OneShot {
public:
    explicit OneShot(const Context& ctx);
    ~OneShot();
    VkCommandBuffer begin(std::string& error);
    bool submit_and_wait(std::string& error);

private:
    const Context& ctx_;
    VkCommandPool pool_ = VK_NULL_HANDLE;
    VkCommandBuffer cmd_ = VK_NULL_HANDLE;
    VkFence fence_ = VK_NULL_HANDLE;
    // Timestamps at the start (TOP_OF_PIPE) and end (BOTTOM_OF_PIPE) of the job (docs/38 §13, round 7);
    // VK_NULL_HANDLE = not supported
    VkQueryPool stamps_ = VK_NULL_HANDLE;
    double ms_per_tick_ = 0.0;
    uint64_t stamp_mask_ = ~uint64_t(0);
};

// Duration of the one-time jobs per thread (docs/38 §13): a GPU job of the development runs in one go, the viewfinder
// waits that long for its fence. The longest job thus determines the longest viewfinder frame during the development.
// What is measured is the wait for the fence after submitting (submit_and_wait).
struct JobStats {
    int count = 0;
    int over_50ms = 0;  // jobs over 50 ms (each one noticeably prolongs a viewfinder image)
    double total_ms = 0.0, max_ms = 0.0;
    const char* max_label = "";
};
JobStats take_job_stats();  // state of this thread since the last call; afterwards counting starts anew
double last_job_ms();        // duration of the last one-time job of this thread (waiting for the fence), 0 = none
// GPU time of the last one-time job of this thread from the timestamps at the start and end; unlike the wait
// on the fence without the work that was in the queue before it (e.g. viewfinder). 0 = no timestamps
double last_job_gpu_ms();

// Label of the jobs of this thread for the duration of the scope (string literal)
class JobLabel {
public:
    explicit JobLabel(const char* label);
    ~JobLabel();
    JobLabel(const JobLabel&) = delete;
    JobLabel& operator=(const JobLabel&) = delete;

private:
    const char* previous_;
};

// Load data into an image (all layers or depth in one go) and make it readable for shaders.
bool upload_image(const Context& ctx, Image& im, const void* data, size_t bytes, std::string& error);
// Like upload_image, but fill writes the data directly into the staging buffer (saves a copy in main memory).
bool upload_image_fill(const Context& ctx, Image& im, size_t bytes, const std::function<void(void*)>& fill,
                       std::string& error);

void transition(VkCommandBuffer cmd, VkImage image, VkImageLayout from, VkImageLayout to, uint32_t layers = 1);

}  // namespace nlg::vk
