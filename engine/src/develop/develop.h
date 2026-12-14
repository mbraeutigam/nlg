// Development v1 (docs/12 M3): DNG → raw stage → bake tables (light from the capture) → film pass at
// full resolution (with halation, adjacency effects, grain) → sRGB 8 bit. A Vulkan context without display.
#pragma once

#include <cstdint>
#include <memory>
#include <limits>
#include <string>
#include <vector>

#include "develop/bokeh.h"
#include "develop/output.h"
#include "develop/plate_light.h"
#include "develop/raw.h"
#include "film/film_pass.h"
#include "film/pack.h"
#include "vk/context.h"

namespace nlg::develop {

struct Request {
    std::string dng_path, pack_dir, film, output;
    preview::BakeOptions bake;           // filter, aging, cross, exposure index
    double cct_k = 0.0;                  // 0 = from the capture (neutral color)
    Meter meter = Meter::Center;
    MeterRegion meter_region;  // face in the raw (docs/22), empty = none
    double view_meter = 0.0;   // viewfinder meter value (docs/22 §4), 0 = none; region = file.zoom
    bool view_limit = false;   // ViewMeter::limit: without tap and face at most VIEW_LIMIT_EV above its own measurement
    bool has_settings = false;           // false = default values of the film
    preview::FilmSettings settings;      // exposure, push, contrast, grain … (as in the viewfinder)
    bool no_grain = false;               // parity tests: grain off (random per pixel)
    bool keep_linear = false;            // tests: linear result in addition (12 B/pixel more)
    OutputOptions file;                  // file output: format, color space, film format, size (docs/09 §3)
    std::vector<std::string> exposures;  // multiple exposure: further captures (DNG, same size; docs/13 §4.1)
    int tile_rows = 0;                   // strip height of the film pass; 0 = automatic (≈ 1.5 MP per strip)
    BokehOptions bokeh;                  // bokeh from the depth map (docs/35 K6), off = without
    // Depth map of the scene (DepthMap, upright over the output crop) for the modules with reads: [scene.depth]; empty =
    // without. A missing or broken map only leaves the depth out (log), the photo is developed anyway.
    std::string depth_path;
};

struct Result {
    int width = 0, height = 0, orientation = 1;
    double cct_k = 0.0, clipped_share = 0.0;
    double raw_ms = 0.0, bake_ms = 0.0, render_ms = 0.0;
    int tiles = 1;                       // strips of the film pass
    double upload_ms = 0.0, gpu_ms = 0.0;  // parts of render_ms: upload scene, film pass with readback
    double bokeh_ms = 0.0;               // part of raw_ms: bokeh on the scene light
    std::string status;
    std::vector<float> linear;           // H × W × 3, linear sRGB (only with keep_linear)
    std::vector<uint8_t> rgba;           // H × W × 4, sRGB-encoded
    std::vector<uint8_t> encoded;        // JPEG or TIFF (output.format), upright; width/height follow
};

class Developer;

// Development space (docs/12 M5): raw stage once, preview image (box mean), baking on a new look, rendering at
// every control change. Uses context and pack of the developer.
class DarkroomSession {
public:
    explicit DarkroomSession(Developer& dev) : dev_(dev) {}
    // view: viewfinder meter value (docs/22 §4), as in the development
    // aspect, zoom: crop of the output as in OutputOptions (output_crop); preview image and region show only
    // this part, bokeh and multiple exposure compute like the development on the whole image.
    // format_long_mm: film format as OutputOptions::format_long_mm (scale of grain, halation and bokeh, docs/49 DEV-02)
    bool open(const std::string& dng_path, int max_size, Meter meter, std::string& error, const ViewMeter& view = {},
              double aspect = 0.0, double zoom = 1.0, double format_long_mm = 36.0);
    // Other format of the photo (aspect, format_long_mm as in open); true if it differs: the next set_look applies it,
    // and the region has to be opened again.
    bool set_format(double aspect, double format_long_mm);
    // Look: film, output, light (0 = measured), filter, aging, cross. Bakes anew.
    bool set_look(const std::string& pack_dir, const std::string& film, const std::string& output, double cct_k,
                  const preview::BakeOptions& options, std::string& error, const BokehOptions& bokeh = {});
    preview::FilmSettings defaults() const;
    // µm per pixel like Developer::develop (format over the long side of the crop): preview image, region at full size
    float preview_um() const { return float(format_long_mm_ * 1000.0) / float(std::max({crop_.w, crop_.h, 1})); }
    float detail_um() const { return float(format_long_mm_ * 1000.0) / float(std::max({full_.width, full_.height, 1})); }
    // settings = nullptr: default values of the look; linear = nullptr: no linear image.
    bool render(const preview::FilmSettings* settings, bool no_grain, std::vector<float>* linear,
                std::vector<uint8_t>& rgba, std::string& error);
    // Like render without a linear image, but sRGB directly into dst (capacity bytes); too small: "buffer too small", without drawing.
    bool render_into(const preview::FilmSettings* settings, bool no_grain, uint8_t* dst, size_t capacity,
                     std::string& error);
    // Multiple exposure (docs/26 §6): develop earlier partial exposures (DNG) once; they apply to every look.
    bool add_exposures(const std::vector<std::string>& paths, Meter meter, std::string& error);
    // Set input input of the module module (FilmPass::set_module_inputs by name, e.g. multi_exposure.ev_last,
    // .matrix, .shift); remembered and set again with every new look. The size of the output image
    // (multi_exposure.image_px) is set by the session itself. Unknown module, unknown input, wrong number n or
    // an input with set_by: engine (multi_exposure.count/image_px, adjacency.amount): false.
    bool set_module_inputs(const char* module, const char* input, const float* v, int n);
    // Depth map of the scene (DepthMap, upright over the output crop) for the modules with reads: [scene.depth]; empty
    // path = without. Read once per path; applies to the current and every new look and to the region. A missing or
    // broken map: false with error, the session continues without depth.
    bool set_scene_depth(const std::string& path, std::string& error);
    // Zoom: region at full resolution. open_detail finishes the raw stage kept by open at full resolution (same
    // exposure as the preview image) and fixes the region size; render_detail draws the region with corner at x, y (full
    // resolution, before rotating) with the current look. Not with bokeh or multiple exposure (these exist only at
    // preview size).
    bool open_detail(int region_w, int region_h, std::string& error);
    bool render_detail(const preview::FilmSettings* settings, int x, int y, std::vector<uint8_t>& rgba, int& ox, int& oy,
                       std::string& error);
    // Like render_detail, but directly into dst (capacity bytes); too small: "buffer too small", without drawing.
    bool render_detail_into(const preview::FilmSettings* settings, int x, int y, uint8_t* dst, size_t capacity, int& ox,
                            int& oy, std::string& error);
    int detail_width() const { return full_.width; }
    int detail_height() const { return full_.height; }
    int detail_region_width() const { return detail_rw_; }
    int detail_region_height() const { return detail_rh_; }
    const Scene& detail_scene() const { return full_; }  // region image (after open_detail), for tests

    const Scene& scene() const { return scene_; }
    // preview image after the crop (before rotating); render delivers this size
    int width() const { return crop_.w; }
    int height() const { return crop_.h; }
    double look_cct() const { return look_cct_; }
    const std::string& status() const { return status_; }

private:
    Developer& dev_;
    Scene scene_;
    LightGrid light_;  // of scene_, for the module input dim_ev; the region uses the same
    double aspect_ = 0.0, zoom_ = 1.0, format_long_mm_ = 36.0;
    Rect crop_;  // crop of the output in scene_
    std::vector<uint8_t> uncropped_;  // whole preview image before the crop (reused)
    // Scene light with bokeh (empty = without) and the values it was computed for: anew only for other values
    std::vector<float> bokeh_xyz_;
    BokehOptions bokeh_;
    bool bokeh_valid_ = false;
    bool update_bokeh(const BokehOptions& b, std::string& error);
    bool prepare_render(const preview::FilmSettings* settings, bool no_grain, std::string& error);  // set values
    std::unique_ptr<preview::FilmPass> pass_;
    std::unique_ptr<preview::OffscreenRenderer> renderer_;  // after pass_: destroyed first
    // Zoom: scene at full resolution, baked tables of the look and own pass for the region
    std::string path_;
    Meter meter_ = Meter::Center;
    ViewMeter view_{};
    Scene full_;
    RawStage stage_;  // raw stage at full resolution from open until open_detail (docs/49 RAW-12)
    int detail_rw_ = 0, detail_rh_ = 0;
    preview::PreviewTables tables_;
    std::unique_ptr<preview::FilmPass> detail_pass_;
    std::unique_ptr<preview::OffscreenRenderer> detail_renderer_;  // after detail_pass_: destroyed first
    double look_cct_ = 0.0;
    std::string status_;
    int max_size_ = 0;
    std::vector<Scene> extras_;  // earlier partial exposures at the size of the preview image
    preview::ModuleInputStore inputs_;  // inputs of the modules set by the caller
    void apply_inputs();                 // inputs_ and image size to pass_
    // Depth map of the scene as read (upright over the output crop), path it came from; empty = without
    std::string depth_path_;
    std::vector<float> depth_map_;
    int depth_mw_ = 0, depth_mh_ = 0;
    // Depth map to pass: over the scene scene_ (with the crop aspect_, zoom_) or the region image full_ (already cropped)
    void apply_depth(preview::FilmPass& pass, bool region);
    bool apply_multi(std::string& error);
};

class Developer {
public:
    // Own Vulkan context (without display).
    bool init(std::string& error);
    // Uses an existing context (tests).
    void use_context(const vk::Context* ctx) { external_ = ctx; }
    ~Developer();

    bool develop(const Request& request, Result& out, std::string& error);
    // Warm-up: run a small gray field through the film pass so the driver compiles the shaders before
    // the first photo comes (otherwise ≈ 0.8 s at the first development after app start, docs/41 §7).
    bool warm_up(const std::string& pack_dir, const std::string& film, const std::string& output, std::string& error);

    const vk::Context& ctx() const { return external_ ? *external_ : own_; }
    // Open the pack or deliver the cached one.
    const preview::Pack* pack(const std::string& dir, std::string& error);

private:
    vk::Context own_{};
    bool own_ready_ = false;
    const vk::Context* external_ = nullptr;
    std::unique_ptr<preview::Pack> pack_;
    std::string pack_dir_;
};

}  // namespace nlg::develop
