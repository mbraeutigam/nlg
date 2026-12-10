#pragma once

// Shared interface of the prepasses of modules (spec modular pipeline, §5.5). A prepass computes an intermediate image
// before the film pass (e.g. the halo of the halation) and binds it via
// FilmPass::set_module_texture to the slot the generator gave its module. FilmExtras creates all prepasses
// from the generated registry (prepass_table, film/gen/module_registry.cpp) and calls them according to scope():
// Global once for the whole image (record_global), Tile per strip (record_tile, margin via tile_margin_px).
// The factory make_prepass_<id> is in modules/<id>/engine.cpp; module.yaml names the class in the field `prepass`.

#include <vulkan/vulkan.h>

#include <cstdint>
#include <memory>
#include <string>
#include <utility>
#include <vector>

#include "film/film_pass.h"
#include "vk/context.h"

namespace nlg::preview {

enum class PrepassScope { Global, Tile };

class Prepass {
public:
    virtual ~Prepass() = default;
    // id of the module (as in module.yaml)
    virtual const char* module_id() const = 0;
    virtual PrepassScope scope() const = 0;
    // Does record draw anything at these controls? (Otherwise the prepass costs nothing.)
    virtual bool enabled(const FilmSettings&) const = 0;
    // Required margin of a strip in pixels (Tile only), without reserve (FilmExtras::tile_margin adds that once
    // on top). Upper bound for all control values: only from tables/pack and um_per_px, never from live controls. The
    // OffscreenRenderer computes the margin once on creation (set_input, often before update), the controls can change
    // afterwards; s is then not the state at drawing time.
    virtual int tile_margin_px(const FilmSettings& s, float um_per_px) const {
        (void)s;
        (void)um_per_px;
        return 0;
    }
    // Create intermediate images for the output size (only on change) and bind them to the film pass
    virtual bool prepare(uint32_t w, uint32_t h, float um_per_px, std::string& error) = 0;
    // Record passes (before the main pass). set0: input image of the caller; push: uv mapping
    virtual bool record(VkCommandBuffer, VkDescriptorSetLayout set0_layout, VkDescriptorSet set0, const float push[8],
                        std::string& error) = 0;
    // Result (after prepare); VK_NULL_HANDLE as long as there is none
    virtual VkImageView output() const = 0;
    // Viewfinder: more economical approximation (viewfinder: approx); the photo never calls this
    virtual void set_viewfinder(bool) {}
    // HQ preview in the viewfinder (FilmExtras::set_hq); false: skip expensive parts. The photo never calls this.
    virtual void set_hq(bool) {}
    // Create the pipeline for an input image with this set layout in advance (after prepare; viewfinder, docs/38 §13)
    virtual bool warm(VkDescriptorSetLayout, std::string&) { return true; }
    // Discard pipelines per set layout (the caller destroys its set layouts)
    virtual void forget_pipelines() {}
    // Recorded but never submitted: surely recompute in the next image
    virtual void invalidate() {}
    // Does the film take the scene light from this result (hook scene.source)? Then an old result shows an old camera
    // image, so the viewfinder must record it in every frame (docs/49 VF-07).
    virtual bool replaces_scene() const { return false; }
};

using PrepassFactory = std::unique_ptr<Prepass> (*)(const vk::Context&, FilmPass&);

// Prepasses of all modules, topologically ordered by reads (generated); without prepasses count = 0.
const std::pair<const char*, PrepassFactory>* prepass_table(int* count);
// Modules whose prepass texture the prepass of entry i of prepass_table reads (reads <module>.<texture>,
// generated); without such textures count = 0.
const char* const* prepass_reads(int i, int* count);

// A prepass for check_prepass_scopes: id of the module, scope() and the modules whose prepass texture it reads
struct PrepassNode {
    std::string id;
    PrepassScope scope;
    std::vector<std::string> reads;
};
// Order Global before Tile: FilmExtras records all global prepasses (record_global) before all strips
// (record_tile). If a prepass with scope() Global reads the texture of a prepass with scope() Tile, it would see an
// outdated image: false and error. FilmExtras checks that on creation.
bool check_prepass_scopes(const std::vector<PrepassNode>& nodes, std::string& error);

}  // namespace nlg::preview
