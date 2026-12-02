#include "vk/compute_smoke.h"

#include <cmath>
#include <cstring>

#include "smoke_comp.h"  // generated from shaders/smoke.comp

namespace nlg::vk {
namespace {

struct Params {
    uint32_t n;
    float scale;
    float offset;
};

// Cleans up all objects of the test in reverse order, also on early abort.
struct Resources {
    VkDevice device = VK_NULL_HANDLE;
    VkBuffer buffer = VK_NULL_HANDLE;
    VkDeviceMemory memory = VK_NULL_HANDLE;
    VkShaderModule shader = VK_NULL_HANDLE;
    VkDescriptorSetLayout set_layout = VK_NULL_HANDLE;
    VkPipelineLayout pipeline_layout = VK_NULL_HANDLE;
    VkPipeline pipeline = VK_NULL_HANDLE;
    VkDescriptorPool pool = VK_NULL_HANDLE;
    VkCommandPool cmd_pool = VK_NULL_HANDLE;
    VkFence fence = VK_NULL_HANDLE;

    ~Resources() {
        if (!device) return;
        if (fence) vkDestroyFence(device, fence, nullptr);
        if (cmd_pool) vkDestroyCommandPool(device, cmd_pool, nullptr);
        if (pool) vkDestroyDescriptorPool(device, pool, nullptr);
        if (pipeline) vkDestroyPipeline(device, pipeline, nullptr);
        if (pipeline_layout) vkDestroyPipelineLayout(device, pipeline_layout, nullptr);
        if (set_layout) vkDestroyDescriptorSetLayout(device, set_layout, nullptr);
        if (shader) vkDestroyShaderModule(device, shader, nullptr);
        if (buffer) vkDestroyBuffer(device, buffer, nullptr);
        if (memory) vkFreeMemory(device, memory, nullptr);
    }
};

#define NLG_VK(call)                                                   \
    do {                                                                 \
        VkResult r_ = (call);                                            \
        if (r_ != VK_SUCCESS) {                                          \
            res.message = std::string(#call) + ": " + result_string(r_); \
            return res;                                                  \
        }                                                                \
    } while (0)

}  // namespace

SmokeResult run_compute_smoke(const Context& ctx, uint32_t n) {
    SmokeResult res;
    Resources rs;
    rs.device = ctx.device;
    const VkDeviceSize size = VkDeviceSize(n) * sizeof(float);
    const Params params{n, 2.0f, 0.5f};

    // Buffer, visible to CPU and GPU (enough for the test)
    VkBufferCreateInfo bci{VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO};
    bci.size = size;
    bci.usage = VK_BUFFER_USAGE_STORAGE_BUFFER_BIT;
    bci.sharingMode = VK_SHARING_MODE_EXCLUSIVE;
    NLG_VK(vkCreateBuffer(ctx.device, &bci, nullptr, &rs.buffer));
    VkMemoryRequirements req;
    vkGetBufferMemoryRequirements(ctx.device, rs.buffer, &req);
    uint32_t type = find_memory_type(ctx, req.memoryTypeBits,
                                     VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
    if (type == UINT32_MAX) {
        res.message = "no host-visible, coherent memory";
        return res;
    }
    VkMemoryAllocateInfo mai{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};
    mai.allocationSize = req.size;
    mai.memoryTypeIndex = type;
    NLG_VK(vkAllocateMemory(ctx.device, &mai, nullptr, &rs.memory));
    NLG_VK(vkBindBufferMemory(ctx.device, rs.buffer, rs.memory, 0));
    void* mapped = nullptr;
    NLG_VK(vkMapMemory(ctx.device, rs.memory, 0, size, 0, &mapped));
    auto* values = static_cast<float*>(mapped);
    for (uint32_t i = 0; i < n; ++i) values[i] = float(i) * 0.25f;

    // Pipeline
    VkShaderModuleCreateInfo smci{VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO};
    smci.codeSize = shader_smoke_comp_size;
    smci.pCode = reinterpret_cast<const uint32_t*>(shader_smoke_comp);
    NLG_VK(vkCreateShaderModule(ctx.device, &smci, nullptr, &rs.shader));

    VkDescriptorSetLayoutBinding binding{};
    binding.binding = 0;
    binding.descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
    binding.descriptorCount = 1;
    binding.stageFlags = VK_SHADER_STAGE_COMPUTE_BIT;
    VkDescriptorSetLayoutCreateInfo dslci{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO};
    dslci.bindingCount = 1;
    dslci.pBindings = &binding;
    NLG_VK(vkCreateDescriptorSetLayout(ctx.device, &dslci, nullptr, &rs.set_layout));

    VkPushConstantRange pcr{VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(Params)};
    VkPipelineLayoutCreateInfo plci{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};
    plci.setLayoutCount = 1;
    plci.pSetLayouts = &rs.set_layout;
    plci.pushConstantRangeCount = 1;
    plci.pPushConstantRanges = &pcr;
    NLG_VK(vkCreatePipelineLayout(ctx.device, &plci, nullptr, &rs.pipeline_layout));

    VkComputePipelineCreateInfo cpci{VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO};
    cpci.stage.sType = VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO;
    cpci.stage.stage = VK_SHADER_STAGE_COMPUTE_BIT;
    cpci.stage.module = rs.shader;
    cpci.stage.pName = "main";
    cpci.layout = rs.pipeline_layout;
    NLG_VK(vkCreateComputePipelines(ctx.device, VK_NULL_HANDLE, 1, &cpci, nullptr, &rs.pipeline));

    // Descriptors
    VkDescriptorPoolSize ps{VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 1};
    VkDescriptorPoolCreateInfo dpci{VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO};
    dpci.maxSets = 1;
    dpci.poolSizeCount = 1;
    dpci.pPoolSizes = &ps;
    NLG_VK(vkCreateDescriptorPool(ctx.device, &dpci, nullptr, &rs.pool));
    VkDescriptorSetAllocateInfo dsai{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO};
    dsai.descriptorPool = rs.pool;
    dsai.descriptorSetCount = 1;
    dsai.pSetLayouts = &rs.set_layout;
    VkDescriptorSet set = VK_NULL_HANDLE;
    NLG_VK(vkAllocateDescriptorSets(ctx.device, &dsai, &set));
    VkDescriptorBufferInfo dbi{rs.buffer, 0, size};
    VkWriteDescriptorSet wds{VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET};
    wds.dstSet = set;
    wds.dstBinding = 0;
    wds.descriptorCount = 1;
    wds.descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
    wds.pBufferInfo = &dbi;
    vkUpdateDescriptorSets(ctx.device, 1, &wds, 0, nullptr);

    // Record and execute
    VkCommandPoolCreateInfo cpi{VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};
    cpi.queueFamilyIndex = ctx.queue_family;
    NLG_VK(vkCreateCommandPool(ctx.device, &cpi, nullptr, &rs.cmd_pool));
    VkCommandBufferAllocateInfo cbai{VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};
    cbai.commandPool = rs.cmd_pool;
    cbai.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
    cbai.commandBufferCount = 1;
    VkCommandBuffer cmd = VK_NULL_HANDLE;
    NLG_VK(vkAllocateCommandBuffers(ctx.device, &cbai, &cmd));
    VkCommandBufferBeginInfo cbbi{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
    cbbi.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
    NLG_VK(vkBeginCommandBuffer(cmd, &cbbi));
    vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, rs.pipeline);
    vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, rs.pipeline_layout, 0, 1, &set, 0, nullptr);
    vkCmdPushConstants(cmd, rs.pipeline_layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(Params), &params);
    vkCmdDispatch(cmd, (n + 63) / 64, 1, 1);
    VkMemoryBarrier barrier{VK_STRUCTURE_TYPE_MEMORY_BARRIER};
    barrier.srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
    barrier.dstAccessMask = VK_ACCESS_HOST_READ_BIT;
    vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_HOST_BIT, 0, 1, &barrier, 0,
                         nullptr, 0, nullptr);
    NLG_VK(vkEndCommandBuffer(cmd));

    VkFenceCreateInfo fci{VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
    NLG_VK(vkCreateFence(ctx.device, &fci, nullptr, &rs.fence));
    VkSubmitInfo si{VK_STRUCTURE_TYPE_SUBMIT_INFO};
    si.commandBufferCount = 1;
    si.pCommandBuffers = &cmd;
    {
        std::lock_guard<std::mutex> q(queue_mutex(ctx.device));  // other threads use the same queue
        NLG_VK(vkQueueSubmit(ctx.queue, 1, &si, rs.fence));
    }
    const VkResult wr = vkWaitForFences(ctx.device, 1, &rs.fence, VK_TRUE, 5'000'000'000ull);
    if (wr != VK_SUCCESS) {
        // rs is destroyed on return: after a timeout first wait to the end (like OneShot), not after a lost device
        if (wr == VK_TIMEOUT) vkWaitForFences(ctx.device, 1, &rs.fence, VK_TRUE, UINT64_MAX);
        res.message = "vkWaitForFences: " + result_string(wr);
        return res;
    }

    // Verify
    for (uint32_t i = 0; i < n; ++i) {
        float expected = float(i) * 0.25f * params.scale + params.offset;
        float err = std::fabs(values[i] - expected);
        if (err > res.max_error) res.max_error = err;
    }
    vkUnmapMemory(ctx.device, rs.memory);
    res.checked = n;
    res.ok = res.max_error <= 1e-4f;
    res.message = res.ok ? "compute shader: " + std::to_string(n) + " values correct"
                         : "compute shader: deviation " + std::to_string(res.max_error);
    return res;
}

}  // namespace nlg::vk
