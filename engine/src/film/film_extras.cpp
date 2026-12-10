#include "film/film_extras.h"

#include <android/log.h>

#include <cassert>
#include <cstring>
#include <memory>
#include <vector>

#include "film/prepass.h"
// Only inclusion of the core from the module folder scene_optics: set_view_bokeh (bokeh is not a module, Plan 5b,
// scope cut 4)
#include "scene_optics/prepass/scene_optics.h"

namespace nlg::preview {

bool check_prepass_scopes(const std::vector<PrepassNode>& nodes, std::string& error) {
    for (const auto& n : nodes) {
        if (n.scope != PrepassScope::Global) continue;
        for (const auto& r : n.reads)
            for (const auto& m : nodes)
                if (m.id == r && m.scope == PrepassScope::Tile) {
                    error = "Prepass " + n.id + " (Global) reads the texture of the prepass " + m.id +
                            " (Tile); record_global runs before record_tile";
                    return false;
                }
    }
    return true;
}

struct FilmExtras::Impl {
    Impl(const vk::Context& ctx, FilmPass& film) {
        int n = 0;
        const auto* table = prepass_table(&n);
        std::vector<PrepassNode> nodes;
        for (int i = 0; i < n; ++i) {
            prepasses.push_back(table[i].second(ctx, film));
            int nr = 0;
            const char* const* reads = prepass_reads(i, &nr);
            nodes.push_back({table[i].first, prepasses.back()->scope(), {reads, reads + nr}});
        }
        if (!check_prepass_scopes(nodes, order_error)) {
            __android_log_print(ANDROID_LOG_ERROR, "nlg.film", "FilmExtras: %s", order_error.c_str());
            assert(false && "Order of the prepasses: Global reads Tile");
        }
    }
    // Prepasses of the modules (generated registry, topologically by reads): light sources (scene_optics), halation,
    // Mackie lines of the film (sabattier_film), adjacency effects (adjacency), Mackie lines of the paper (sabattier_paper)
    std::vector<std::unique_ptr<Prepass>> prepasses;
    // Error from check_prepass_scopes (empty = fine); prepare_global reports it
    std::string order_error;
};

FilmExtras::FilmExtras(const vk::Context& ctx, FilmPass& film) : film_(film), impl_(new Impl(ctx, film)) {}
FilmExtras::~FilmExtras() { delete impl_; }
void FilmExtras::set_viewfinder(bool on) {
    for (auto& p : impl_->prepasses) p->set_viewfinder(on);
}
void FilmExtras::set_hq(bool on) {
    for (auto& p : impl_->prepasses) p->set_hq(on);
}

int FilmExtras::active_stages() const {
    int n = 0;
    for (const auto& p : impl_->prepasses) n += int(p->enabled(film_.last_settings()));
    return n;
}

FilmSettings without_hq(FilmSettings s) {
    // Modules (module.yaml without_hq): bloom, halation, color fringing, lateral CA, adjacency effects
    apply_module_without_hq(s);
    return s;
}

FilmSettings viewfinder_settings(FilmSettings s, bool hq) {
    apply_module_viewfinder(s);
    return hq ? s : without_hq(s);
}

bool FilmExtras::prepare(uint32_t width, uint32_t height, float um_per_px, std::string& error) {
    return prepare_global(width, height, um_per_px, error) && prepare_tile(width, height, um_per_px, error);
}

bool FilmExtras::record(VkCommandBuffer cmd, VkDescriptorSetLayout set0_layout, VkDescriptorSet set0, const float push[8],
                        std::string& error, bool scene_only) {
    if (!scene_only)
        return record_global(cmd, set0_layout, set0, push, error) && record_tile(cmd, set0_layout, set0, push, error);
    for (PrepassScope scope : {PrepassScope::Global, PrepassScope::Tile})  // same order as record_global, record_tile
        for (auto& p : impl_->prepasses)
            if (p->scope() == scope && p->replaces_scene() && !p->record(cmd, set0_layout, set0, push, error))
                return false;
    return true;
}

// Bokeh is not a module (spec, non-goal) but part of the prepass of the light sources: the only special case
void FilmExtras::set_view_bokeh(const ViewBokehParams* p, ViewBokeh* engine) {
    for (auto& pre : impl_->prepasses)
        if (std::strcmp(pre->module_id(), "scene_optics") == 0)
            static_cast<SceneOptics*>(pre.get())->set_bokeh(p, engine);
}

bool FilmExtras::warm(VkDescriptorSetLayout set0_layout, std::string& error) {
    for (auto& p : impl_->prepasses)
        if (!p->warm(set0_layout, error)) return false;
    return true;
}

void FilmExtras::invalidate() {
    for (auto& p : impl_->prepasses) p->invalidate();
}

void FilmExtras::forget_pipelines() {
    for (auto& p : impl_->prepasses) p->forget_pipelines();
}

bool FilmExtras::prepare_global(uint32_t width, uint32_t height, float um_per_px, std::string& error) {
    if (!impl_->order_error.empty()) {
        error = impl_->order_error;
        return false;
    }
    film_.set_geometry(float(width), float(height), um_per_px);
    for (auto& p : impl_->prepasses)
        if (p->scope() == PrepassScope::Global && !p->prepare(width, height, um_per_px, error)) return false;
    return true;
}

bool FilmExtras::record_global(VkCommandBuffer cmd, VkDescriptorSetLayout set0_layout, VkDescriptorSet set0,
                               const float push[8], std::string& error) {
    for (auto& p : impl_->prepasses)
        if (p->scope() == PrepassScope::Global && !p->record(cmd, set0_layout, set0, push, error)) return false;
    return true;
}

bool FilmExtras::prepare_tile(uint32_t width, uint32_t tile_height, float um_per_px, std::string& error) {
    for (auto& p : impl_->prepasses)
        if (p->scope() == PrepassScope::Tile && !p->prepare(width, tile_height, um_per_px, error)) return false;
    return true;
}

bool FilmExtras::record_tile(VkCommandBuffer cmd, VkDescriptorSetLayout set0_layout, VkDescriptorSet set0,
                             const float push[8], std::string& error) {
    for (auto& p : impl_->prepasses)
        if (p->scope() == PrepassScope::Tile && !p->record(cmd, set0_layout, set0, push, error)) return false;
    return true;
}

int FilmExtras::tile_margin(float um_per_px) const {
    // Sum of the margins of all prepasses per strip: they build on each other (Mackie lines of the film go into the
    // adjacency effects, the adjacency effects into the Mackie lines of the paper). Light sources and halation compute
    // globally and do not count.
    int sum = 0;
    for (const auto& p : impl_->prepasses)
        if (p->scope() == PrepassScope::Tile) sum += p->tile_margin_px(film_.last_settings(), um_per_px);
    // 2 pixels of reserve once, as soon as any margin is needed at all
    return sum > 0 ? sum + 2 : 0;
}

}  // namespace nlg::preview
