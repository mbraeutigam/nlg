// Shared building blocks for small full-screen passes (halation, adjacency effects): shader modules, render pass with
// one color target (readable afterwards in the fragment shader), pipeline for the full-screen triangle with dynamic viewport.
#pragma once

#include <vulkan/vulkan.h>

#include <cstdint>
#include <string>

#include "vk/context.h"

namespace nlg::preview {

bool make_module(const vk::Context& ctx, const unsigned char* code, size_t size, VkShaderModule& out, std::string& error);
// load = true: content is preserved (for accumulating), the target is readable beforehand (SHADER_READ_ONLY).
bool make_color_pass(const vk::Context& ctx, VkFormat format, VkRenderPass& out, std::string& error, bool load = false);
bool make_fullscreen_pipeline(const vk::Context& ctx, VkShaderModule vert, VkShaderModule frag, VkRenderPass rp,
                              VkPipelineLayout layout, VkPipeline& out, std::string& error, bool additive = false);
// Blending of the color targets: none, additive or with the blend constant a (result = a · new + (1 − a) · existing,
// a via vkCmdSetBlendConstants, dynamic; crossfade in the viewfinder). The version with bool additive remains for
// older callers.
enum class Blend { None, Add, Constant };
// attachments: number of color targets (1 … 4, all with the same blending; must match the render pass).
bool make_fullscreen_pipeline(const vk::Context& ctx, VkShaderModule vert, VkShaderModule frag, VkRenderPass rp,
                              VkPipelineLayout layout, VkPipeline& out, std::string& error, Blend blend,
                              uint32_t attachments = 1, const VkSpecializationInfo* frag_spec = nullptr);
// Render pass with count (1 … 4) color targets of the same format for several outputs in one pass (bokeh in the
// viewfinder: color and share). Content beforehand irrelevant (DONT_CARE), ready for reading afterwards.
bool make_color_pass_mrt(const vk::Context& ctx, VkFormat format, uint32_t count, VkRenderPass& out, std::string& error);
// Framebuffer with count color targets (order like the targets of the render pass).
bool make_framebuffer_mrt(const vk::Context& ctx, VkRenderPass rp, const VkImageView* views, uint32_t count, uint32_t w,
                          uint32_t h, VkFramebuffer& out);
bool make_framebuffer(const vk::Context& ctx, VkRenderPass rp, VkImageView view, uint32_t w, uint32_t h,
                      VkFramebuffer& out);
// Begin the render pass, set viewport and scissor.
void begin_pass(VkCommandBuffer cmd, VkRenderPass rp, VkFramebuffer fb, uint32_t w, uint32_t h);
// Draw only rows y0 to y1 (exclusive): render area and scissor to the band, viewport over the whole
// target (gl_FragCoord as when drawing without bands). From the second band on use a render pass with LOAD so
// the previous bands are preserved.
void begin_pass_rows(VkCommandBuffer cmd, VkRenderPass rp, VkFramebuffer fb, uint32_t w, uint32_t h, uint32_t y0,
                     uint32_t y1);

// Split long GPU jobs (docs/38 §13): if a PassSplit is set for the calling thread, end_pass calls split() after
// every render pass (submit, wait, begin the same command buffer anew). The commands stay
// the same and in the same order on the same queue, so the result too; only the viewfinder can draw between the
// parts. Afterwards every pass binds pipeline and sets anew (begin_pass sets viewport and scissor).
struct PassSplit {
    bool (*split)(void* user) = nullptr;
    void* user = nullptr;
    bool failed = false;
};
// Sets the splitter of the thread for the lifetime of the object (nullptr = none)
class ScopedPassSplit {
public:
    explicit ScopedPassSplit(PassSplit* s);
    ~ScopedPassSplit();
    ScopedPassSplit(const ScopedPassSplit&) = delete;
    ScopedPassSplit& operator=(const ScopedPassSplit&) = delete;

private:
    PassSplit* previous_;
};
// If a splitter is set for this thread, i.e. are jobs submitted after every render pass?
bool split_active();
// vkCmdEndRenderPass and, if set, split the job here; label names the partial job in vk::JobStats
// (string literal; nullptr keeps the label of the caller)
void end_pass(VkCommandBuffer cmd, const char* label = nullptr);

}  // namespace nlg::preview
