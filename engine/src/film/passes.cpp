#include "film/passes.h"

#include "vk/resources.h"

namespace nlg::preview {

bool make_module(const vk::Context& ctx, const unsigned char* code, size_t size, VkShaderModule& out, std::string& error) {
    VkShaderModuleCreateInfo smci{VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO};
    smci.codeSize = size;
    smci.pCode = reinterpret_cast<const uint32_t*>(code);
    const VkResult r = vkCreateShaderModule(ctx.device, &smci, nullptr, &out);
    if (r != VK_SUCCESS) {
        out = VK_NULL_HANDLE;  // the driver may leave the handle undefined on failure
        return error = "vkCreateShaderModule: " + vk::result_string(r), false;
    }
    return true;
}

bool make_color_pass(const vk::Context& ctx, VkFormat format, VkRenderPass& out, std::string& error, bool load) {
    VkAttachmentDescription att{};
    att.format = format;
    att.samples = VK_SAMPLE_COUNT_1_BIT;
    att.loadOp = load ? VK_ATTACHMENT_LOAD_OP_LOAD : VK_ATTACHMENT_LOAD_OP_DONT_CARE;
    att.storeOp = VK_ATTACHMENT_STORE_OP_STORE;
    att.stencilLoadOp = VK_ATTACHMENT_LOAD_OP_DONT_CARE;
    att.stencilStoreOp = VK_ATTACHMENT_STORE_OP_DONT_CARE;
    att.initialLayout = load ? VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL : VK_IMAGE_LAYOUT_UNDEFINED;
    att.finalLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
    VkAttachmentReference ref{0, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL};
    VkSubpassDescription sub{};
    sub.pipelineBindPoint = VK_PIPELINE_BIND_POINT_GRAPHICS;
    sub.colorAttachmentCount = 1;
    sub.pColorAttachments = &ref;
    // Previous pass writes, this one reads; this one writes, the next reads in the fragment shader
    VkSubpassDependency deps[2]{};
    deps[0] = {VK_SUBPASS_EXTERNAL, 0, VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
               VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT | VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,
               VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK_ACCESS_SHADER_READ_BIT,
               VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT, 0};
    deps[1] = {0, VK_SUBPASS_EXTERNAL, VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,
               VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT, VK_ACCESS_SHADER_READ_BIT, 0};
    VkRenderPassCreateInfo rpci{VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO};
    rpci.attachmentCount = 1;
    rpci.pAttachments = &att;
    rpci.subpassCount = 1;
    rpci.pSubpasses = &sub;
    rpci.dependencyCount = 2;
    rpci.pDependencies = deps;
    const VkResult r = vkCreateRenderPass(ctx.device, &rpci, nullptr, &out);
    if (r != VK_SUCCESS) return error = "vkCreateRenderPass: " + vk::result_string(r), false;
    return true;
}

bool make_fullscreen_pipeline(const vk::Context& ctx, VkShaderModule vert, VkShaderModule frag, VkRenderPass rp,
                              VkPipelineLayout layout, VkPipeline& out, std::string& error, bool additive) {
    return make_fullscreen_pipeline(ctx, vert, frag, rp, layout, out, error, additive ? Blend::Add : Blend::None);
}

bool make_fullscreen_pipeline(const vk::Context& ctx, VkShaderModule vert, VkShaderModule frag, VkRenderPass rp,
                              VkPipelineLayout layout, VkPipeline& out, std::string& error, Blend blend,
                              uint32_t attachments, const VkSpecializationInfo* frag_spec) {
    VkPipelineShaderStageCreateInfo stages[2]{};
    stages[0] = {VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO, nullptr, 0, VK_SHADER_STAGE_VERTEX_BIT, vert, "main"};
    stages[1] = {VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO, nullptr, 0, VK_SHADER_STAGE_FRAGMENT_BIT, frag, "main",
                 frag_spec};
    VkPipelineVertexInputStateCreateInfo vi{VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO};
    VkPipelineInputAssemblyStateCreateInfo ia{VK_STRUCTURE_TYPE_PIPELINE_INPUT_ASSEMBLY_STATE_CREATE_INFO};
    ia.topology = VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST;
    VkPipelineViewportStateCreateInfo vps{VK_STRUCTURE_TYPE_PIPELINE_VIEWPORT_STATE_CREATE_INFO};
    vps.viewportCount = 1;
    vps.scissorCount = 1;
    VkPipelineRasterizationStateCreateInfo rs{VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO};
    rs.polygonMode = VK_POLYGON_MODE_FILL;
    rs.cullMode = VK_CULL_MODE_NONE;
    rs.lineWidth = 1.0f;
    VkPipelineMultisampleStateCreateInfo ms{VK_STRUCTURE_TYPE_PIPELINE_MULTISAMPLE_STATE_CREATE_INFO};
    ms.rasterizationSamples = VK_SAMPLE_COUNT_1_BIT;
    VkPipelineColorBlendAttachmentState cba{};
    cba.colorWriteMask = 0xF;
    if (blend == Blend::Add) {  // target += source (accumulating weighted blurs)
        cba.blendEnable = VK_TRUE;
        cba.srcColorBlendFactor = cba.dstColorBlendFactor = VK_BLEND_FACTOR_ONE;
        cba.srcAlphaBlendFactor = cba.dstAlphaBlendFactor = VK_BLEND_FACTOR_ONE;
        cba.colorBlendOp = cba.alphaBlendOp = VK_BLEND_OP_ADD;
    } else if (blend == Blend::Constant) {  // target = a · source + (1 − a) · target, a from vkCmdSetBlendConstants
        cba.blendEnable = VK_TRUE;
        cba.srcColorBlendFactor = cba.srcAlphaBlendFactor = VK_BLEND_FACTOR_CONSTANT_ALPHA;
        cba.dstColorBlendFactor = cba.dstAlphaBlendFactor = VK_BLEND_FACTOR_ONE_MINUS_CONSTANT_ALPHA;
        cba.colorBlendOp = cba.alphaBlendOp = VK_BLEND_OP_ADD;
    }
    VkPipelineColorBlendAttachmentState cbas[4] = {cba, cba, cba, cba};
    VkPipelineColorBlendStateCreateInfo cb{VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO};
    cb.attachmentCount = attachments < 1 ? 1 : (attachments > 4 ? 4 : attachments);
    cb.pAttachments = cbas;
    VkDynamicState dyn[] = {VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR, VK_DYNAMIC_STATE_BLEND_CONSTANTS};
    VkPipelineDynamicStateCreateInfo ds{VK_STRUCTURE_TYPE_PIPELINE_DYNAMIC_STATE_CREATE_INFO};
    ds.dynamicStateCount = blend == Blend::Constant ? 3 : 2;
    ds.pDynamicStates = dyn;
    VkGraphicsPipelineCreateInfo gpci{VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO};
    gpci.stageCount = 2;
    gpci.pStages = stages;
    gpci.pVertexInputState = &vi;
    gpci.pInputAssemblyState = &ia;
    gpci.pViewportState = &vps;
    gpci.pRasterizationState = &rs;
    gpci.pMultisampleState = &ms;
    gpci.pColorBlendState = &cb;
    gpci.pDynamicState = &ds;
    gpci.layout = layout;
    gpci.renderPass = rp;
    const VkResult r = vkCreateGraphicsPipelines(ctx.device, ctx.pipeline_cache, 1, &gpci, nullptr, &out);
    if (r != VK_SUCCESS) return error = "vkCreateGraphicsPipelines: " + vk::result_string(r), false;
    return true;
}

bool make_color_pass_mrt(const vk::Context& ctx, VkFormat format, uint32_t count, VkRenderPass& out, std::string& error) {
    VkAttachmentDescription att[4]{};
    VkAttachmentReference ref[4]{};
    count = count > 4 ? 4 : count;
    for (uint32_t i = 0; i < count; ++i) {
        att[i].format = format;
        att[i].samples = VK_SAMPLE_COUNT_1_BIT;
        att[i].loadOp = VK_ATTACHMENT_LOAD_OP_DONT_CARE;
        att[i].storeOp = VK_ATTACHMENT_STORE_OP_STORE;
        att[i].stencilLoadOp = VK_ATTACHMENT_LOAD_OP_DONT_CARE;
        att[i].stencilStoreOp = VK_ATTACHMENT_STORE_OP_DONT_CARE;
        att[i].initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;
        att[i].finalLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        ref[i] = {i, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL};
    }
    VkSubpassDescription sub{};
    sub.pipelineBindPoint = VK_PIPELINE_BIND_POINT_GRAPHICS;
    sub.colorAttachmentCount = count;
    sub.pColorAttachments = ref;
    // like make_color_pass: previous pass writes, this one reads; this one writes, the next reads
    VkSubpassDependency deps[2]{};
    deps[0] = {VK_SUBPASS_EXTERNAL, 0, VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
               VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT | VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,
               VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK_ACCESS_SHADER_READ_BIT,
               VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT, 0};
    deps[1] = {0, VK_SUBPASS_EXTERNAL, VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,
               VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT, VK_ACCESS_SHADER_READ_BIT, 0};
    VkRenderPassCreateInfo rpci{VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO};
    rpci.attachmentCount = count;
    rpci.pAttachments = att;
    rpci.subpassCount = 1;
    rpci.pSubpasses = &sub;
    rpci.dependencyCount = 2;
    rpci.pDependencies = deps;
    const VkResult r = vkCreateRenderPass(ctx.device, &rpci, nullptr, &out);
    if (r != VK_SUCCESS) return error = "vkCreateRenderPass: " + vk::result_string(r), false;
    return true;
}

bool make_framebuffer_mrt(const vk::Context& ctx, VkRenderPass rp, const VkImageView* views, uint32_t count, uint32_t w,
                          uint32_t h, VkFramebuffer& out) {
    VkFramebufferCreateInfo fci{VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO};
    fci.renderPass = rp;
    fci.attachmentCount = count;
    fci.pAttachments = views;
    fci.width = w;
    fci.height = h;
    fci.layers = 1;
    return vkCreateFramebuffer(ctx.device, &fci, nullptr, &out) == VK_SUCCESS;
}

bool make_framebuffer(const vk::Context& ctx, VkRenderPass rp, VkImageView view, uint32_t w, uint32_t h,
                      VkFramebuffer& out) {
    VkFramebufferCreateInfo fci{VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO};
    fci.renderPass = rp;
    fci.attachmentCount = 1;
    fci.pAttachments = &view;
    fci.width = w;
    fci.height = h;
    fci.layers = 1;
    return vkCreateFramebuffer(ctx.device, &fci, nullptr, &out) == VK_SUCCESS;
}

namespace {
thread_local PassSplit* t_split = nullptr;
}  // namespace

ScopedPassSplit::ScopedPassSplit(PassSplit* s) : previous_(t_split) { t_split = s; }
ScopedPassSplit::~ScopedPassSplit() { t_split = previous_; }

bool split_active() { return t_split && !t_split->failed && t_split->split; }

void end_pass(VkCommandBuffer cmd, const char* label) {
    vkCmdEndRenderPass(cmd);
    if (!t_split || t_split->failed || !t_split->split) return;
    if (!label) {
        t_split->failed = !t_split->split(t_split->user);
        return;
    }
    vk::JobLabel scope(label);
    t_split->failed = !t_split->split(t_split->user);
}

void begin_pass(VkCommandBuffer cmd, VkRenderPass rp, VkFramebuffer fb, uint32_t w, uint32_t h) {
    const VkRect2D sc{{0, 0}, {w, h}};
    const VkViewport vp{0, 0, float(w), float(h), 0, 1};
    VkRenderPassBeginInfo rpbi{VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO};
    rpbi.renderPass = rp;
    rpbi.framebuffer = fb;
    rpbi.renderArea = sc;
    vkCmdBeginRenderPass(cmd, &rpbi, VK_SUBPASS_CONTENTS_INLINE);
    vkCmdSetViewport(cmd, 0, 1, &vp);
    vkCmdSetScissor(cmd, 0, 1, &sc);
}

void begin_pass_rows(VkCommandBuffer cmd, VkRenderPass rp, VkFramebuffer fb, uint32_t w, uint32_t h, uint32_t y0,
                     uint32_t y1) {
    const VkRect2D sc{{0, int32_t(y0)}, {w, y1 - y0}};
    const VkViewport vp{0, 0, float(w), float(h), 0, 1};
    VkRenderPassBeginInfo rpbi{VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO};
    rpbi.renderPass = rp;
    rpbi.framebuffer = fb;
    rpbi.renderArea = sc;
    vkCmdBeginRenderPass(cmd, &rpbi, VK_SUBPASS_CONTENTS_INLINE);
    vkCmdSetViewport(cmd, 0, 1, &vp);
    vkCmdSetScissor(cmd, 0, 1, &sc);
}

}  // namespace nlg::preview
