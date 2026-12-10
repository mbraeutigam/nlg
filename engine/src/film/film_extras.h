// Additional passes before the film pass (FilmExtras): prepasses of the modules from the generated registry, plus the
// viewfinder values without_hq and viewfinder_settings. Formerly engine/src/film/optics.h; the classes SceneOptics and
// MultiExposure have lived in their module folders since Plan 5b, task 3.
#pragma once

#include <vulkan/vulkan.h>

#include <cstdint>
#include <string>

#include "film/film_pass.h"
#include "film/view_bokeh.h"

namespace nlg::preview {

// All additional passes before the main pass in the right order: prepasses of the modules (prepass_table,
// topologically by reads: light sources → halation → Mackie lines of the film → adjacency effects → Mackie lines of the paper).
class FilmExtras {
public:
    FilmExtras(const vk::Context& ctx, FilmPass& film);
    ~FilmExtras();
    // Viewfinder: more economical prepasses of the modules (Prepass::set_viewfinder, e.g. halation). The photo never calls this.
    void set_viewfinder(bool on);
    // HQ preview in the viewfinder (docs/09 §4.1); false: Prepass::set_hq for all prepasses of the modules (SceneOptics
    // without light-source blocks). Bloom, halation and adjacency effects are switched off by without_hq via the
    // controls. The photo never calls this.
    void set_hq(bool on);
    // After prepare: number of prepasses of the modules that record would draw (light sources/bokeh, halation,
    // adjacency effects, Mackie lines); for tests.
    int active_stages() const;
    // Creates intermediate images for the output size and sets the geometry of the film pass.
    bool prepare(uint32_t width, uint32_t height, float um_per_px, std::string& error);
    // scene_only (viewfinder during a photo development, docs/38 §13): record only the prepasses that replace the
    // scene light (Prepass::replaces_scene); the others keep their result of the previous image.
    bool record(VkCommandBuffer cmd, VkDescriptorSetLayout set0_layout, VkDescriptorSet set0, const float push[8],
                std::string& error, bool scene_only = false);
    // Strips (12 M3): light sources and halation once for the whole image, Mackie lines and adjacency effects per strip
    // (width × tile_height, origin via FilmPass::set_tile_origin, uv mapping via push).
    bool prepare_global(uint32_t width, uint32_t height, float um_per_px, std::string& error);
    bool record_global(VkCommandBuffer cmd, VkDescriptorSetLayout set0_layout, VkDescriptorSet set0, const float push[8],
                       std::string& error);
    bool prepare_tile(uint32_t width, uint32_t tile_height, float um_per_px, std::string& error);
    // Bokeh in the viewfinder (docs/35 K6); null = off.
    void set_view_bokeh(const ViewBokehParams* p, ViewBokeh* engine);
    bool record_tile(VkCommandBuffer cmd, VkDescriptorSetLayout set0_layout, VkDescriptorSet set0, const float push[8],
                     std::string& error);
    // Viewfinder (docs/38 §13): after prepare create the pipelines for input images with this set layout in advance, so
    // that record builds none in the frame path. May run outside the viewfinder's lock as long as nothing uses these
    // prepasses at the same time.
    bool warm(VkDescriptorSetLayout set0_layout, std::string& error);
    // Discard pipelines per set layout of the input image (viewfinder: before destroying its set layouts)
    void forget_pipelines();
    // Recorded passes were never submitted: recompute everything in the next image (Prepass::invalidate)
    void invalidate();
    // Required margin of a strip in pixels: sum of the margins of the prepasses per strip (Prepass::tile_margin_px,
    // upper bound for all controls; adjacency effects and Mackie lines ceil(4 σ) each), plus 2 pixels of reserve once
    // as soon as the sum is above 0. Depends only on tables and um_per_px, not on controls.
    int tile_margin(float um_per_px) const;

private:
    FilmPass& film_;
    struct Impl;
    Impl* impl_;
};

// HQ preview in the viewfinder off (docs/09 §4.1, docs/07 §9): lateral CA, color fringing, halation, adjacency effects
// and bloom to 0. Together with FilmExtras::set_hq(false) the viewfinder draws no prepass except bokeh and Mackie
// lines; film tables, grain and all other controls stay. Only for the viewfinder, never for the photo. The values of
// the modules are in their module.yaml (without_hq, apply_module_without_hq).
FilmSettings without_hq(FilmSettings s);
// Controls for the viewfinder: values from module.yaml viewfinder_set (apply_module_viewfinder), without HQ preview plus
// without_hq. Only for the viewfinder, never for the photo.
FilmSettings viewfinder_settings(FilmSettings s, bool hq);

}  // namespace nlg::preview
