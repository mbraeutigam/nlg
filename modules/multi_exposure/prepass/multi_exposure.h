// Multiple exposure (docs/13 §4.1): sum H of the further partial exposures at output size, shader
// multi_exposure_src.frag next to it. Code in the module folder (Plan 5b, task 3, formerly engine/src/film/optics.h), but
// not a prepass of the registry: callers are the viewfinder (keeps the class across film changes) and OffscreenRenderer
// (film_pass.cpp). They include this header from the module folder.
#pragma once

#include <vulkan/vulkan.h>

#include <array>
#include <cstdint>
#include <map>
#include <string>

#include "film/film_pass.h"
#include "vk/context.h"
#include "vk/resources.h"

namespace nlg::preview {

// Bind the sum of the further exposures to the film pass: count as the input count of the module
// multi_exposure (modules/multi_exposure/engine.cpp) and, with rebind, view as its texture (source: external). Whether the
// texture must be rebound is decided by the caller (MultiExposure::bind). view = VK_NULL_HANDLE sets the
// count to 0; with rebind it additionally unbinds the texture (placeholder), without rebind the binding stays (no
// descriptor write).
void bind_multi_exposure(FilmPass& film, VkImageView view, int count, bool rebind);

// Weights of the further exposure number index (0 = first further one) for MultiExposure::record_add (docs/50 C1). While
// the multiple exposure is selected (1, 1, 1, 0): every exposure into all layers, with its own time. Otherwise the further
// exposures are the frames of a burst (trichrome): frame index + 2 only into layer index + 1 (green from frame 2, blue
// from frame 3, nothing from later frames), with the time of the main exposure (w[3] = 1).
void burst_frame_weights(const FilmPass& film, int index, float w[4]);
// Burst frames (multiple exposure not selected) are developed with the meter scale of the main exposure, not metered
// on their own: a different metering per frame would tint the image (docs/50 C1).
bool burst_shares_meter(const FilmPass& film);

// Push constants of modules/sequence/prepass/sequence_fold.frag: frame k, kind, slit, reverse; upright x axis of the
// crop, number of frames n; upright y axis of the crop, 0
using FoldParams = std::array<float, 12>;

// Multiple exposure (docs/13 §4.1): sum H of the further partial exposures at output size (multi_exposure_src, accumulated).
// In the viewfinder the ghost image of the previous capture(s), in development the further captures. Survives
// film changes (set_film).
class MultiExposure {
public:
    MultiExposure(const vk::Context& ctx, FilmPass& film) : ctx_(ctx), film_(&film) {}
    ~MultiExposure();
    MultiExposure(const MultiExposure&) = delete;
    MultiExposure& operator=(const MultiExposure&) = delete;

    void set_film(FilmPass& film);
    // Create the target for the output size. With a new size an existing sum is scaled into the new target
    // (synchronous GPU job), so the count stays; if that is not possible, the sum starts over.
    bool prepare(uint32_t width, uint32_t height, std::string& error);
    // Add one further exposure from the input image (set0, uv mapping push). weights: layer weights and time flag of
    // multi_exposure_src (burst_frame_weights); nullptr = (1, 1, 1, 0), the multiple exposure.
    bool record_add(VkCommandBuffer cmd, VkDescriptorSetLayout set0_layout, VkDescriptorSet set0, const float push[8],
                    std::string& error, const float* weights = nullptr);
    // Burst modes of the module sequence (docs/50 #41 to #45): add the share of frame params[0] (image of frame) to the
    // folded scene image (XYZ) in the target, which then holds no sum H. Frame 0 starts it. main: the main frame (frame 0).
    bool record_fold(VkCommandBuffer cmd, VkDescriptorSetLayout set0_layout, VkDescriptorSet frame, VkDescriptorSet main,
                     const FoldParams& params, std::string& error);
    VkImageView view() const { return target_.view; }
    void clear();
    // Like clear, and also free the target (viewfinder: about 21 MB that are only needed for a ghost image)
    void release();
    int count() const { return count_; }
    // State before a frame whose commands are then never submitted (viewfinder): count back, as long as the content
    // of the target was kept (otherwise the sum stays empty)
    struct Mark {
        int count = 0;
        uint32_t resets = 0;
    };
    Mark mark() const { return {count_, resets_}; }
    void rollback(const Mark& m) {
        if (m.resets == resets_) count_ = m.count;
    }
    // Discard pipelines per set layout (the caller destroys its set layouts; a new one may have the same handle)
    void forget_pipelines() { destroy_pipelines(); }
    // Bind the result to the film pass (count for the intermittency). It writes the texture into the set only if
    // film, target or view have changed since this instance last bound: the viewfinder calls bind() every
    // frame, and a running frame may still use the set.
    void bind();

private:
    bool create_static(std::string& error);
    void destroy_pipelines();
    // Scale the content of from into target_ (one-time job, waits for the GPU)
    bool copy_into_target(const vk::Image& from, std::string& error);

    const vk::Context& ctx_;
    FilmPass* film_;
    bool static_ok_ = false;  // create_static complete
    uint32_t width_ = 0, height_ = 0;
    int count_ = 0;
    uint32_t generation_ = 0;  // counts newly created or freed targets (prepare, release)
    uint32_t resets_ = 0;      // counts discarded contents of the target (prepare without a copy, release)
    // Last bound by this instance (film, view, target); bound_film_ = nullptr: never yet or new film
    FilmPass* bound_film_ = nullptr;
    VkImageView bound_view_ = VK_NULL_HANDLE;
    uint32_t bound_generation_ = 0;
    vk::Image target_;
    VkFramebuffer fb_ = VK_NULL_HANDLE;
    VkRenderPass rp_ = VK_NULL_HANDLE, rp_load_ = VK_NULL_HANDLE;
    VkShaderModule vert_ = VK_NULL_HANDLE, frag_ = VK_NULL_HANDLE;
    struct Pipe {
        VkPipelineLayout layout = VK_NULL_HANDLE;
        VkPipeline first = VK_NULL_HANDLE, add = VK_NULL_HANDLE;
    };
    void destroy_pipe(Pipe& p);
    std::map<VkDescriptorSetLayout, Pipe> pipes_;
    Pipe fold_;  // record_fold, for fold_layout_
    VkDescriptorSetLayout fold_layout_ = VK_NULL_HANDLE, empty_layout_ = VK_NULL_HANDLE;
    VkShaderModule fold_frag_ = VK_NULL_HANDLE;
    VkDescriptorSetLayout film_layout_ = VK_NULL_HANDLE;
};

}  // namespace nlg::preview
