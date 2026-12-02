// Vulkan foundation: instance, physical device, logical device with queue.
#pragma once

#include <vulkan/vulkan.h>

#include <cstdint>
#include <mutex>
#include <string>

namespace nlg::vk {

struct ContextOptions {
    // Display: swapchain (Android surface), import of AHardwareBuffer, YCbCr sampler (viewfinder, docs/07).
    bool display = false;
    // Name of the cache file for compiled pipelines in the folder from set_pipeline_cache_dir; nullptr = memory only.
    const char* cache_name = nullptr;
};

struct Context {
    VkInstance instance = VK_NULL_HANDLE;
    VkPhysicalDevice physical = VK_NULL_HANDLE;
    VkDevice device = VK_NULL_HANDLE;
    VkQueue queue = VK_NULL_HANDLE;
    uint32_t queue_family = 0;
    uint32_t api_version = 0;
    std::string device_name;
    uint32_t vendor_id = 0;  // Vulkan vendor ID of the device (0x106b = Apple, emulator on the Mac)
    VkPhysicalDeviceMemoryProperties memory{};
    bool display = false;            // display extensions active
    bool queue_family_foreign = false;  // VK_EXT_queue_family_foreign available
    // Compiled pipelines for the lifetime of the context (mobile GPUs compile shaders when the pipeline is created;
    // the development creates new ones per photo)
    VkPipelineCache pipeline_cache = VK_NULL_HANDLE;
    std::string cache_path;  // file of the pipeline cache (empty = do not save)
    mutable size_t cache_saved = 0;  // size at load or last save
    // Set by OneShot after VK_ERROR_DEVICE_LOST or a job that did not finish in time. A lost device stays lost: all
    // later jobs fail at once, the owner must create a new context. hung: the GPU may still use the resources of the
    // job; they are leaked instead of freed (destroy_buffer, destroy_image, OneShot, destroy_context).
    mutable bool lost = false;
    mutable bool hung = false;
};

// Creates the context (Vulkan 1.1). Returns false and fills `error` if that is not possible.
bool create_context(Context& ctx, std::string& error, const ContextOptions& options = {});
void destroy_context(Context& ctx);

// Folder for pipeline caches on disk (app: cache folder). Mobile GPUs compile shaders when the pipeline is created,
// the film shader needs over a second for that; with the cache only on the first start after an installation.
void set_pipeline_cache_dir(const std::string& dir);
// Save the pipeline cache if it has grown since loading or the last save (atomic via a temporary file).
void save_pipeline_cache(const Context& ctx);

// Find a memory type with the desired properties; UINT32_MAX if none fits.
uint32_t find_memory_type(const Context& ctx, uint32_t type_bits, VkMemoryPropertyFlags wanted);

// Lock for accesses to the queue of a device (vkQueueSubmit, vkQueuePresentKHR, vkQueueWaitIdle,
// vkDeviceWaitIdle) that Vulkan requires to be externally synchronized. The viewfinder uploads new film tables on a
// different thread than it draws on. Per device (docs/38 §13): Vulkan requires the synchronization only for the queues
// of the same VkDevice (vkDeviceWaitIdle: all queues of this device). The development has its own device; with a
// shared lock the viewfinder's present would wait for its vkDeviceWaitIdle.
std::mutex& queue_mutex(VkDevice device);

std::string version_string(uint32_t api_version);
std::string result_string(VkResult r);

}  // namespace nlg::vk
