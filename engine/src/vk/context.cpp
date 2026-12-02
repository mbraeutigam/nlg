#include "vk/context.h"

#include <cstdio>
#include <cstring>
#include <fstream>
#include <iterator>
#include <map>
#include <memory>
#include <vector>

namespace nlg::vk {

std::string version_string(uint32_t v) {
    return std::to_string(VK_API_VERSION_MAJOR(v)) + "." + std::to_string(VK_API_VERSION_MINOR(v)) + "." +
           std::to_string(VK_API_VERSION_PATCH(v));
}

std::string result_string(VkResult r) {
    switch (r) {
        case VK_SUCCESS: return "VK_SUCCESS";
        case VK_SUBOPTIMAL_KHR: return "VK_SUBOPTIMAL_KHR";
        case VK_ERROR_OUT_OF_DATE_KHR: return "VK_ERROR_OUT_OF_DATE_KHR";
        case VK_ERROR_SURFACE_LOST_KHR: return "VK_ERROR_SURFACE_LOST_KHR";
        case VK_ERROR_NATIVE_WINDOW_IN_USE_KHR: return "VK_ERROR_NATIVE_WINDOW_IN_USE_KHR";
        case VK_ERROR_OUT_OF_HOST_MEMORY: return "VK_ERROR_OUT_OF_HOST_MEMORY";
        case VK_ERROR_OUT_OF_DEVICE_MEMORY: return "VK_ERROR_OUT_OF_DEVICE_MEMORY";
        case VK_ERROR_INITIALIZATION_FAILED: return "VK_ERROR_INITIALIZATION_FAILED";
        case VK_ERROR_DEVICE_LOST: return "VK_ERROR_DEVICE_LOST";
        case VK_ERROR_INCOMPATIBLE_DRIVER: return "VK_ERROR_INCOMPATIBLE_DRIVER";
        case VK_ERROR_FEATURE_NOT_PRESENT: return "VK_ERROR_FEATURE_NOT_PRESENT";
        case VK_ERROR_EXTENSION_NOT_PRESENT: return "VK_ERROR_EXTENSION_NOT_PRESENT";
        case VK_ERROR_LAYER_NOT_PRESENT: return "VK_ERROR_LAYER_NOT_PRESENT";
        case VK_ERROR_FORMAT_NOT_SUPPORTED: return "VK_ERROR_FORMAT_NOT_SUPPORTED";
        case VK_ERROR_INVALID_EXTERNAL_HANDLE: return "VK_ERROR_INVALID_EXTERNAL_HANDLE";
        default: return "VkResult " + std::to_string(static_cast<int>(r));
    }
}

namespace {

bool has_extension(const std::vector<VkExtensionProperties>& list, const char* name) {
    for (const auto& e : list)
        if (std::strcmp(e.extensionName, name) == 0) return true;
    return false;
}

std::mutex& cache_mutex() {
    static std::mutex m;
    return m;
}

std::string& cache_dir() {
    static std::string dir;
    return dir;
}

// Pass saved data only if the header matches this device (not every driver checks that itself)
bool cache_matches(const std::vector<char>& data, VkPhysicalDevice physical) {
    if (data.size() < 32) return false;
    uint32_t head[4];
    std::memcpy(head, data.data(), sizeof head);
    VkPhysicalDeviceProperties p{};
    vkGetPhysicalDeviceProperties(physical, &p);
    return head[0] >= 32 && head[1] == VK_PIPELINE_CACHE_HEADER_VERSION_ONE && head[2] == p.vendorID &&
           head[3] == p.deviceID && std::memcmp(data.data() + 16, p.pipelineCacheUUID, VK_UUID_SIZE) == 0;
}

}  // namespace

void set_pipeline_cache_dir(const std::string& dir) {
    std::lock_guard<std::mutex> lock(cache_mutex());
    cache_dir() = dir;
}

void save_pipeline_cache(const Context& ctx) {
    if (!ctx.pipeline_cache || ctx.cache_path.empty()) return;
    std::lock_guard<std::mutex> lock(cache_mutex());
    size_t size = 0;
    if (vkGetPipelineCacheData(ctx.device, ctx.pipeline_cache, &size, nullptr) != VK_SUCCESS || size <= ctx.cache_saved)
        return;
    std::vector<char> data(size);
    if (vkGetPipelineCacheData(ctx.device, ctx.pipeline_cache, &size, data.data()) != VK_SUCCESS) return;
    const std::string tmp = ctx.cache_path + ".tmp";
    {
        std::ofstream out(tmp, std::ios::binary | std::ios::trunc);
        if (!out.write(data.data(), std::streamsize(size))) return;
    }
    if (std::rename(tmp.c_str(), ctx.cache_path.c_str()) == 0) ctx.cache_saved = size;
}

bool create_context(Context& ctx, std::string& error, const ContextOptions& options) {
    uint32_t loader_version = VK_API_VERSION_1_0;
    // vkEnumerateInstanceVersion exists only from 1.1; without it the loader is 1.0.
    auto enumerate_version = reinterpret_cast<PFN_vkEnumerateInstanceVersion>(
        vkGetInstanceProcAddr(VK_NULL_HANDLE, "vkEnumerateInstanceVersion"));
    if (enumerate_version) enumerate_version(&loader_version);
    if (loader_version < VK_API_VERSION_1_1) {
        error = "Vulkan 1.1 not available (loader " + version_string(loader_version) + ")";
        return false;
    }

    std::vector<const char*> instance_ext;
    if (options.display) {
        instance_ext.push_back(VK_KHR_SURFACE_EXTENSION_NAME);
#ifdef VK_USE_PLATFORM_ANDROID_KHR
        instance_ext.push_back(VK_KHR_ANDROID_SURFACE_EXTENSION_NAME);
#endif
    }
    VkApplicationInfo app{VK_STRUCTURE_TYPE_APPLICATION_INFO};
    app.pApplicationName = "NLG";
    app.pEngineName = "nlg_engine";
    app.apiVersion = VK_API_VERSION_1_1;
    VkInstanceCreateInfo ici{VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO};
    ici.pApplicationInfo = &app;
    ici.enabledExtensionCount = static_cast<uint32_t>(instance_ext.size());
    ici.ppEnabledExtensionNames = instance_ext.data();
    VkResult r = vkCreateInstance(&ici, nullptr, &ctx.instance);
    if (r != VK_SUCCESS) {
        error = "vkCreateInstance: " + result_string(r);
        return false;
    }

    uint32_t count = 0;
    vkEnumeratePhysicalDevices(ctx.instance, &count, nullptr);
    std::vector<VkPhysicalDevice> devices(count);
    if (count) vkEnumeratePhysicalDevices(ctx.instance, &count, devices.data());

    // Display needs a queue for graphics and compute; real GPUs before software renderers.
    const VkQueueFlags needed = options.display ? (VK_QUEUE_GRAPHICS_BIT | VK_QUEUE_COMPUTE_BIT) : VK_QUEUE_COMPUTE_BIT;
    int best_score = -1;
    for (VkPhysicalDevice dev : devices) {
        VkPhysicalDeviceProperties props;
        vkGetPhysicalDeviceProperties(dev, &props);
        if (props.apiVersion < VK_API_VERSION_1_1) continue;
        uint32_t qcount = 0;
        vkGetPhysicalDeviceQueueFamilyProperties(dev, &qcount, nullptr);
        std::vector<VkQueueFamilyProperties> families(qcount);
        vkGetPhysicalDeviceQueueFamilyProperties(dev, &qcount, families.data());
        for (uint32_t i = 0; i < qcount; ++i) {
            if ((families[i].queueFlags & needed) != needed) continue;
            int score = props.deviceType == VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU ? 3
                      : props.deviceType == VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU   ? 2
                      : props.deviceType == VK_PHYSICAL_DEVICE_TYPE_CPU            ? 0
                                                                                    : 1;
            if (score > best_score) {
                best_score = score;
                ctx.physical = dev;
                ctx.queue_family = i;
                ctx.api_version = props.apiVersion;
                ctx.device_name = props.deviceName;
                ctx.vendor_id = props.vendorID;
            }
            break;
        }
    }
    if (ctx.physical == VK_NULL_HANDLE) {
        error = "no Vulkan 1.1 device with a suitable queue (" + std::to_string(count) + " devices)";
        destroy_context(ctx);
        return false;
    }
    vkGetPhysicalDeviceMemoryProperties(ctx.physical, &ctx.memory);

    std::vector<const char*> device_ext;
    VkPhysicalDeviceSamplerYcbcrConversionFeatures ycbcr{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SAMPLER_YCBCR_CONVERSION_FEATURES};
    VkPhysicalDeviceFeatures2 features2{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2};
    if (options.display) {
        uint32_t ecount = 0;
        vkEnumerateDeviceExtensionProperties(ctx.physical, nullptr, &ecount, nullptr);
        std::vector<VkExtensionProperties> available(ecount);
        vkEnumerateDeviceExtensionProperties(ctx.physical, nullptr, &ecount, available.data());
        const char* required[] = {VK_KHR_SWAPCHAIN_EXTENSION_NAME,
#ifdef VK_USE_PLATFORM_ANDROID_KHR
                                  VK_ANDROID_EXTERNAL_MEMORY_ANDROID_HARDWARE_BUFFER_EXTENSION_NAME,
#endif
        };
        for (const char* name : required) {
            if (!has_extension(available, name)) {
                error = std::string("missing Vulkan extension: ") + name;
                destroy_context(ctx);
                return false;
            }
            device_ext.push_back(name);
        }
        // Dependencies of the AHardwareBuffer import; core in Vulkan 1.1, some drivers list them anyway.
        const char* promoted[] = {VK_KHR_SAMPLER_YCBCR_CONVERSION_EXTENSION_NAME, VK_KHR_EXTERNAL_MEMORY_EXTENSION_NAME,
                                  VK_KHR_DEDICATED_ALLOCATION_EXTENSION_NAME, VK_KHR_GET_MEMORY_REQUIREMENTS_2_EXTENSION_NAME,
                                  VK_KHR_MAINTENANCE1_EXTENSION_NAME, VK_KHR_BIND_MEMORY_2_EXTENSION_NAME};
        for (const char* name : promoted)
            if (has_extension(available, name)) device_ext.push_back(name);
        if (has_extension(available, VK_EXT_QUEUE_FAMILY_FOREIGN_EXTENSION_NAME)) {
            device_ext.push_back(VK_EXT_QUEUE_FAMILY_FOREIGN_EXTENSION_NAME);
            ctx.queue_family_foreign = true;
        }
        features2.pNext = &ycbcr;
        vkGetPhysicalDeviceFeatures2(ctx.physical, &features2);
        if (!ycbcr.samplerYcbcrConversion) {
            error = "device does not support YCbCr samplers (samplerYcbcrConversion)";
            destroy_context(ctx);
            return false;
        }
        // enable only what is needed
        features2.features = VkPhysicalDeviceFeatures{};
        ycbcr.samplerYcbcrConversion = VK_TRUE;
    }

    float priority = 1.0f;
    VkDeviceQueueCreateInfo qci{VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO};
    qci.queueFamilyIndex = ctx.queue_family;
    qci.queueCount = 1;
    qci.pQueuePriorities = &priority;
    VkDeviceCreateInfo dci{VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO};
    dci.pNext = options.display ? &features2 : nullptr;
    dci.queueCreateInfoCount = 1;
    dci.pQueueCreateInfos = &qci;
    dci.enabledExtensionCount = static_cast<uint32_t>(device_ext.size());
    dci.ppEnabledExtensionNames = device_ext.data();
    r = vkCreateDevice(ctx.physical, &dci, nullptr, &ctx.device);
    if (r != VK_SUCCESS) {
        error = "vkCreateDevice: " + result_string(r);
        destroy_context(ctx);
        return false;
    }
    vkGetDeviceQueue(ctx.device, ctx.queue_family, 0, &ctx.queue);
    ctx.display = options.display;
    VkPipelineCacheCreateInfo pcci{VK_STRUCTURE_TYPE_PIPELINE_CACHE_CREATE_INFO};
    std::vector<char> saved;
    if (options.cache_name) {
        std::lock_guard<std::mutex> lock(cache_mutex());
        if (!cache_dir().empty()) ctx.cache_path = cache_dir() + "/" + options.cache_name + ".vkcache";
    }
    if (!ctx.cache_path.empty()) {
        std::ifstream in(ctx.cache_path, std::ios::binary);
        saved.assign(std::istreambuf_iterator<char>(in), std::istreambuf_iterator<char>());
        if (cache_matches(saved, ctx.physical)) {
            pcci.initialDataSize = saved.size();
            pcci.pInitialData = saved.data();
            ctx.cache_saved = saved.size();
        }
    }
    if (vkCreatePipelineCache(ctx.device, &pcci, nullptr, &ctx.pipeline_cache) != VK_SUCCESS)
        ctx.pipeline_cache = VK_NULL_HANDLE;  // works without a cache too
    return true;
}

std::mutex& queue_mutex(VkDevice device) {
    // One lock per device; entries stay until process end (few devices, a reused handle gets only the same
    // lock)
    static std::mutex registry;
    static std::map<VkDevice, std::unique_ptr<std::mutex>> by_device;
    std::lock_guard<std::mutex> lock(registry);
    auto& m = by_device[device];
    if (!m) m = std::make_unique<std::mutex>();
    return *m;
}

void destroy_context(Context& ctx) {
    if (ctx.hung) {  // the GPU may still run a job of this device: leak it instead of destroying it under the GPU
        ctx = Context{};
        return;
    }
    save_pipeline_cache(ctx);
    if (ctx.pipeline_cache) vkDestroyPipelineCache(ctx.device, ctx.pipeline_cache, nullptr);
    if (ctx.device) vkDestroyDevice(ctx.device, nullptr);
    if (ctx.instance) vkDestroyInstance(ctx.instance, nullptr);
    ctx = Context{};
}

uint32_t find_memory_type(const Context& ctx, uint32_t type_bits, VkMemoryPropertyFlags wanted) {
    for (uint32_t i = 0; i < ctx.memory.memoryTypeCount; ++i) {
        if ((type_bits & (1u << i)) && (ctx.memory.memoryTypes[i].propertyFlags & wanted) == wanted) return i;
    }
    return UINT32_MAX;
}

}  // namespace nlg::vk
