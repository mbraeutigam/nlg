#include "develop/develop.h"
#include "multi_exposure/prepass/multi_exposure.h"
#include "util/parallel.h"
#include "util/activity.h"

#include <android/log.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstring>
#include <vector>

namespace nlg::develop {

namespace {
// Burst frame with the meter scale of the main exposure instead of its own (burst_shares_meter)
void rescale_meter(Scene& sc, double main_scale) {
    if (sc.meter_scale <= 0.0) return;
    const float k = float(main_scale / sc.meter_scale);
    for (float& v : sc.xyz) v *= k;
    sc.meter_scale = main_scale;
}

// Frame of a burst: meter scale of the main exposure. The frames that the module sequence folds into one image also get
// its exposure (time × ISO): the auto exposure can drift during the burst, and the bands would show steps
void match_burst_frame(Scene& sc, const Scene& main, const preview::FilmPass& pass) {
    double scale = main.meter_scale;
    if (pass.modules_on()[preview::kModule_sequence] && main.exposure > 0.0 && sc.exposure > 0.0)
        scale *= main.exposure / sc.exposure;
    rescale_meter(sc, scale);
}

// Strips. Always in strips: one GPU job for a whole 11 MP image ran ≈ 1 s (Pixel, 2026-11-15) and
// blocked the viewfinder and the system's screen for that long; ≈ 90 ms per MP, so ≈ 0.15 s per strip.
// While the viewfinder is running (docs/38 §13): smaller strips, so a viewfinder image waits at most one strip on
// the GPU. Measurements on the Pixel (2720 × 4080 = 11.1 MP):
// - 0.5 MP (22 strips, ≈ 40 ms): viewfinder 70–83 ms per image, film phase 3.3 s.
// - 0.25 MP (45 strips, ≈ 20 ms) with light prepasses: viewfinder 29–30 fps, film phase 3.9–4.9 s; per job
//   ≈ 68 ms, i.e. two viewfinder intervals, because before each strip it waited for the image after next.
// Now it waits only if no viewfinder image came since the last strip (yield_to_viewfinder with seen); per
// strip then about max(strip + viewfinder GPU, viewfinder interval). 0.3 MP: 37 strips of ≈ 24 ms, viewfinder GPU during
// the development ≈ 12 ms → ≈ 36 ms per strip and viewfinder image (≈ 28 fps), 37 × 36 ms ≈ 1.3 s, plus light sources/halation
// (≈ 10 partial jobs, ≈ 0.35 s) and upload/encoding (≈ 0.6 s) → film phase ≈ 2.3 s. Larger strips would hardly shorten the
// phase (the viewfinder images in between remain) but slow down the viewfinder.
// The result does not depend on the strip height (test_develop: develop_memory).
constexpr size_t kTilePixelsViewfinder = 300000;

// Strip height with the viewfinder running by the measured GPU time (docs/38 §13, round 7): on a warm device
// strips of 0.3 MP took up to 63 ms, a viewfinder image waited that long. From the strips of the last photo the height
// for the next follows: median GPU time per pixel of the target (strip with margin), target median kStripeTargetMs, at most
// kTilePixelsViewfinder, at least max(kStripeMinRows, 2 × margin) rows. Within a photo the height
// stays fixed (the target is created at strip height). What is measured is the GPU time from timestamps, not the wait for
// the fence: that contains the viewfinder's work queued before it (32 and 73 rows both waited ≈ 32 ms). The image
// does not depend on the height.
// Lower limit: twice the margin, so the margin makes up at most half of the target. Target 28 ms, because strips of
// 0.3 MP on a cool device need about 29 ms GPU time: cool, it stays at 0.3 MP at no cost, warm gets smaller.
constexpr double kStripeTargetMs = 28.0;
constexpr int kStripeMinRows = 32;  // lower limit together with 2 × margin (see above)
std::atomic<double> g_stripe_ns_per_px{0.0};  // 0 = nothing measured yet
std::atomic<int> g_stripe_margin{0};

int viewfinder_tile_rows(int width) {
    const int w = std::max(width, 1);
    const int margin = g_stripe_margin.load();
    const int lo = std::max(kStripeMinRows, 2 * margin);
    const int hi = std::max(lo, int(kTilePixelsViewfinder / size_t(w)));
    const double ns_per_px = g_stripe_ns_per_px.load();
    if (ns_per_px <= 0.0) return hi;
    const int rows = int(kStripeTargetMs * 1e6 / ns_per_px / w) - 2 * margin;
    return std::clamp(rows, lo, hi);
}

void learn_stripes(const preview::OffscreenRenderer& r, int width) {
    std::vector<double> ms = r.stripe_ms();
    if (ms.size() < 3 || r.tile_height() <= 0) return;
    std::nth_element(ms.begin(), ms.begin() + ms.size() / 2, ms.end());
    const double ns_per_px = ms[ms.size() / 2] * 1e6 / (double(r.tile_height()) * std::max(width, 1));
    const double old = g_stripe_ns_per_px.load();
    g_stripe_ns_per_px = old > 0.0 ? 0.4 * old + 0.6 * ns_per_px : ns_per_px;  // follows the warmth within 1–2 photos
    g_stripe_margin = r.tile_margin();
}
}  // namespace
namespace {

// Up direction of the photo for every module with an input orientation (module.yaml inputs): the film pass runs on the
// scene in sensor orientation, the photo is turned upright only at the output (EXIF orientation of the scene)
void set_scene_orientation(preview::FilmPass& pass, int orientation) {
    const float o = float(orientation);
    int count = 0;
    const preview::ModuleInputInfo* inputs = preview::module_input_table(&count);
    for (int i = 0; i < count; ++i)
        if (std::strcmp(inputs[i].name, "orientation") == 0) pass.set_module_inputs(inputs[i].module_id, "orientation", &o, 1);
}

// Depth map of the scene for the film pass (modules with reads: [scene.depth]): the map lies upright over the output
// crop (aspect, zoom); the film pass sees the scene in sensor orientation. Sampled onto a grid with the aspect of the
// scene and at most kSceneDepthSide on the long side (the map itself has about 518 px); the shader interpolates.
constexpr int kSceneDepthSide = 1024;

bool apply_scene_depth(preview::FilmPass& pass, const std::vector<float>& map, int mw, int mh, int scene_w, int scene_h,
                       int orientation, double aspect, double zoom, std::string& error) {
#if NLG_BOKEH
    if (map.empty() || scene_w <= 0 || scene_h <= 0) return pass.set_scene_depth(nullptr, 0, 0, error);
    const double k = std::min(1.0, double(kSceneDepthSide) / double(std::max(scene_w, scene_h)));
    const int w = std::max(1, int(std::lround(scene_w * k))), h = std::max(1, int(std::lround(scene_h * k)));
    BokehOptions o;
    o.aspect = aspect;
    o.zoom = zoom;
    std::vector<float> depth;
    float focus = 0.0f;
    depth_for_scene(map, mw, mh, w, h, orientation, o, depth, focus);
    return pass.set_scene_depth(depth.data(), w, h, error);
#else  // the release build has no depth estimation: no map ever comes
    (void)map, (void)mw, (void)mh, (void)scene_w, (void)scene_h, (void)orientation, (void)aspect, (void)zoom;
    return pass.set_scene_depth(nullptr, 0, 0, error);
#endif
}

bool read_scene_depth(const std::string& path, std::vector<float>& map, int& mw, int& mh, std::string& error) {
    map.clear();
    mw = mh = 0;
#if NLG_BOKEH
    return read_depth_map(path, mw, mh, map, error);
#else
    (void)path;
    return error = "depth map: not in this build", false;
#endif
}

double ms_since(std::chrono::steady_clock::time_point t0) {
    return std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
}

// Adopt all user controls (also strength and the blocks from docs/33); the values of the pass
// (input, encoding, pixel size, grain image) stay as in base. New controls thus take effect without
// additions here also in the photo and in the darkroom.
preview::FilmSettings with_user_settings(const preview::FilmSettings& base, const preview::FilmSettings& u) {
    preview::FilmSettings s = u;
    s.camera_input = base.camera_input;
    s.encode_srgb = base.encode_srgb;
    s.um_per_px = base.um_per_px;
    s.frame = base.frame;
    return s;
}

// Move crop r of an image with w columns and c values per pixel to the start of data (in place: each row
// lands before or on its source)
template <typename T>
void crop_rows(T* data, int w, int c, const Rect& r) {
    for (int y = 0; y < r.h; ++y)
        std::memmove(data + size_t(y) * r.w * c, data + (size_t(r.y + y) * w + r.x) * c, size_t(r.w) * c * sizeof(T));
}

}  // namespace

bool Developer::init(std::string& error) {
    if (own_ready_) return true;
    vk::ContextOptions options;
    options.cache_name = "develop";
    if (!vk::create_context(own_, error, options)) return false;
    own_ready_ = true;
    return true;
}

Developer::~Developer() {
    if (own_ready_) vk::destroy_context(own_);
}

const preview::Pack* Developer::pack(const std::string& dir, std::string& error) {
    if (!pack_ || pack_dir_ != dir) {
        auto p = std::make_unique<preview::Pack>();
        if (!p->open(dir, error)) return nullptr;
        pack_ = std::move(p);
        pack_dir_ = dir;
    }
    return pack_.get();
}

// --- Development space --------------------------------------------------------------------------------------------

bool DarkroomSession::open(const std::string& dng_path, int max_size, Meter meter, std::string& error,
                          const ViewMeter& view, double aspect, double zoom, double format_long_mm) {
    RawImage raw;
    if (!read_dng(dng_path, raw, error)) return false;
    scene_ = Scene{};
    bokeh_xyz_.clear();
    bokeh_valid_ = false;
    detail_renderer_.reset();
    detail_pass_.reset();
    full_ = Scene{};
    stage_ = RawStage{};
    renderer_.reset();
    pass_.reset();
    extras_.clear();
    max_size_ = max_size;
    path_ = dng_path;
    meter_ = meter;
    view_ = view;
    aspect_ = aspect;
    zoom_ = zoom;
    format_long_mm_ = format_long_mm > 0.0 ? format_long_mm : 36.0;
    // Keep the raw stage at full resolution for open_detail (docs/49 RAW-12): no second read and development
    if (!raw_stage(raw, stage_, error) || !finish_scene(stage_, true, meter, scene_, error, max_size, {}, view)) {
        stage_ = RawStage{};
        return false;
    }
    // Crop as in Developer::develop (output_crop on the scene before rotating), so the preview shows the format
    // of the photo
    crop_ = output_crop(scene_.width, scene_.height, aspect_, zoom_);
    light_ = light_grid(scene_.xyz, scene_.width, scene_.height, zoom_);
    return true;
}

bool DarkroomSession::set_format(double aspect, double format_long_mm) {
    if (aspect == aspect_ && format_long_mm == format_long_mm_) return false;
    aspect_ = aspect;
    format_long_mm_ = format_long_mm;
    crop_ = output_crop(scene_.width, scene_.height, aspect_, zoom_);
    bokeh_valid_ = false;  // computed for the scale of the old format
    detail_renderer_.reset();
    detail_pass_.reset();
    full_ = Scene{};  // was cropped to the old format
    detail_rw_ = detail_rh_ = 0;
    return true;
}

bool DarkroomSession::add_exposures(const std::vector<std::string>& paths, Meter meter, std::string& error) {
    // Develop all first: on an error the previous partial exposures stay as they were
    std::vector<Scene> extras;
    for (const std::string& p : paths) {
        RawImage raw;
        Scene sc;
        if (!read_dng(p, raw, error) || !develop_scene(raw, meter, sc, error, max_size_)) return false;
        if (sc.width != scene_.width || sc.height != scene_.height || sc.orientation != scene_.orientation)
            return error = "further exposure: different size or orientation", false;
        extras.push_back(std::move(sc));
    }
    extras_ = std::move(extras);
    // A second call replaces the partial exposures; without clearing the renderer would count the old ones twice
    if (renderer_) renderer_->clear_exposures();
    return renderer_ ? apply_multi(error) : true;
}

bool DarkroomSession::set_module_inputs(const char* module, const char* input, const float* v, int n) {
    if (!inputs_.set(module, input, v, n)) return false;
    if (pass_) apply_inputs();
    return true;
}

bool DarkroomSession::set_scene_depth(const std::string& path, std::string& error) {
    if (path == depth_path_) return true;
    depth_path_.clear();
    depth_map_.clear();
    depth_mw_ = depth_mh_ = 0;
    bool ok = true;
    if (!path.empty()) {
        ok = read_scene_depth(path, depth_map_, depth_mw_, depth_mh_, error);
        if (ok) depth_path_ = path;
    }
    if (pass_) apply_depth(*pass_, false);
    if (detail_pass_) apply_depth(*detail_pass_, true);
    return ok;
}

void DarkroomSession::apply_depth(preview::FilmPass& pass, bool region) {
    std::string error;
    const Scene& sc = region ? full_ : scene_;
    // The region image is already the crop: the map lies over all of it
    if (!apply_scene_depth(pass, depth_map_, depth_mw_, depth_mh_, sc.width, sc.height, sc.orientation,
                           region ? 0.0 : aspect_, region ? 1.0 : zoom_, error))
        __android_log_print(ANDROID_LOG_WARN, "nlg.develop", "depth of the scene: %s", error.c_str());
}

void DarkroomSession::apply_inputs() {
    inputs_.apply(*pass_);
    set_scene_orientation(*pass_, scene_.orientation);
    // Position of the earlier exposure in the preview image (docs/26 §6): reference is its size (before the crop)
    const float size[2] = {float(scene_.width), float(scene_.height)};
    pass_->set_module_inputs("multi_exposure", "image_px", size, 2);
}

// Attach partial exposures to the (new) renderer, set weighting and position
bool DarkroomSession::apply_multi(std::string& error) {
    const bool shared = pass_ && preview::burst_shares_meter(*pass_);
    for (const Scene& sc : extras_) {
        if (!shared) {
            if (!renderer_->add_exposure(sc.xyz, sc.width, sc.height, error)) return false;
            continue;
        }
        Scene copy = sc;  // burst frame: meter scale of the main exposure (the stored frame keeps its own)
        match_burst_frame(copy, scene_, *pass_);
        if (!renderer_->add_exposure(copy.xyz, copy.width, copy.height, error, int(extras_.size()) + 1)) return false;
    }
    apply_inputs();
    return true;
}

bool DarkroomSession::update_bokeh(const BokehOptions& b, std::string& error) {
    // Comparison over all fields (operator== in bokeh.h): two lenses that differ in only one value
    // are recomputed. On a change the old result is discarded and recomputed from the scene light; from
    // the pass of the previous lens nothing is reused (build rule P14, docs/42 §8.2).
    if (bokeh_valid_ && b == bokeh_) return true;
    bokeh_xyz_.clear();
    bokeh_valid_ = false;
#if NLG_BOKEH
    if (b.on) {
        bokeh_xyz_ = scene_.xyz;
        // Like Developer::develop: long side of the format onto the long side of the crop, here in preview pixels, so the
        // blur relative to the image is the same as in the export
        const float um = preview_um();
        if (!apply_bokeh(bokeh_xyz_, scene_.width, scene_.height, scene_.orientation, um, b, error, &dev_.ctx())) {
            bokeh_xyz_.clear();
            return false;
        }
    }
#else
    (void)error;
#endif
    bokeh_ = b;
    bokeh_valid_ = true;
    return true;
}

bool DarkroomSession::set_look(const std::string& pack_dir, const std::string& film, const std::string& output,
                               double cct_k, const preview::BakeOptions& options, std::string& error,
                               const BokehOptions& bokeh) {
    if (scene_.xyz.empty()) return error = "no image opened", false;
    if (!update_bokeh(bokeh, error)) return false;
    const preview::Pack* pk = dev_.pack(pack_dir, error);
    if (!pk) return false;
    const double cct = cct_k > 0.0 ? cct_k : scene_.cct;
    preview::PreviewTables tables;
    if (!pk->bake(film, output, cct, tables, error, options)) return false;
    auto pass = std::make_unique<preview::FilmPass>(dev_.ctx());
    if (!pass->create(tables, error)) return false;
    renderer_.reset();
    pass_ = std::move(pass);
    renderer_ = std::make_unique<preview::OffscreenRenderer>(dev_.ctx(), *pass_);
    detail_renderer_.reset();  // region: new look, pass anew at the next drawing
    detail_pass_.reset();
    tables_ = tables;
    preview::FilmSettings s0 = pass_->defaults();  // the renderer sizes the prepasses at this pixel size (set_input)
    s0.um_per_px = preview_um();
    pass_->update(s0);
    if (!renderer_->set_input(bokeh_xyz_.empty() ? scene_.xyz : bokeh_xyz_, scene_.width, scene_.height, error)) {
        renderer_.reset();
        pass_.reset();
        return false;
    }
    look_cct_ = cct;
    status_ = tables.status;
    apply_depth(*pass_, false);
    if (extras_.empty()) {  // remembered inputs also without further exposures (like set_module_inputs with a pass)
        apply_inputs();
        return true;
    }
    return apply_multi(error);
}

preview::FilmSettings DarkroomSession::defaults() const { return pass_ ? pass_->defaults() : preview::FilmSettings{}; }

bool DarkroomSession::prepare_render(const preview::FilmSettings* settings, bool no_grain, std::string& error) {
    if (!pass_) return error = "no look set", false;
    preview::FilmSettings s = pass_->defaults();
    if (settings) s = with_user_settings(s, *settings);
    if (no_grain && !preview::set_module_param(s, "grain.strength", 0.0f))
        __android_log_print(ANDROID_LOG_ERROR, "nlg.develop", "no_grain: control grain.strength is missing");
    s.camera_input = false;
    s.encode_srgb = false;
    // Grain, halation and adjacency effects at the scale of the photo (format over the crop), in preview pixels
    s.um_per_px = preview_um();
    // Relate the vignette to the crop of the photo (format, zoom), as in Developer::develop
    s.frame_w = float(crop_.w) / float(std::max(scene_.width, 1));
    s.frame_h = float(crop_.h) / float(std::max(scene_.height, 1));
    set_plate_light(*pass_, s, light_);
    pass_->update(s);
    if (renderer_ && renderer_->exposures_stale()) {  // controls of the module sequence changed: fold the burst again
        renderer_->clear_exposures();
        if (!apply_multi(error)) return false;
        pass_->update(s);  // with the inputs that the fold has set
    }
    return true;
}

bool DarkroomSession::render(const preview::FilmSettings* settings, bool no_grain, std::vector<float>* linear,
                             std::vector<uint8_t>& rgba, std::string& error) {
    if (!prepare_render(settings, no_grain, error) || !renderer_->render_rgba8(rgba, linear, error)) return false;
    if (crop_.w == scene_.width && crop_.h == scene_.height) return true;
    crop_rows(rgba.data(), scene_.width, 4, crop_);
    rgba.resize(size_t(crop_.w) * crop_.h * 4);
    if (linear) {
        crop_rows(linear->data(), scene_.width, 3, crop_);
        linear->resize(size_t(crop_.w) * crop_.h * 3);
    }
    return true;
}

bool DarkroomSession::render_into(const preview::FilmSettings* settings, bool no_grain, uint8_t* dst, size_t capacity,
                                  std::string& error) {
    if (crop_.w == scene_.width && crop_.h == scene_.height)
        return prepare_render(settings, no_grain, error) && renderer_->render_rgba8(dst, capacity, error);
    const size_t row = size_t(crop_.w) * 4;
    if (capacity < row * size_t(crop_.h)) return error = "buffer too small", false;
    if (!prepare_render(settings, no_grain, error) || !renderer_->render_rgba8(uncropped_, nullptr, error)) return false;
    for (int y = 0; y < crop_.h; ++y)
        std::memcpy(dst + size_t(y) * row, uncropped_.data() + (size_t(crop_.y + y) * scene_.width + crop_.x) * 4, row);
    return true;
}

bool DarkroomSession::open_detail(int region_w, int region_h, std::string& error) {
    if (scene_.xyz.empty()) return error = "no image opened", false;
    if (bokeh_.on || !extras_.empty()) return error = "Region not with bokeh or multiple exposure", false;
    if (full_.xyz.empty()) {
        if (stage_.rgb.empty()) {  // not kept: read and develop again
            RawImage raw;
            if (!read_dng(path_, raw, error) || !raw_stage(raw, stage_, error)) return false;
        }
        Scene full;
        const bool ok = finish_scene(stage_, false, meter_, full, error, 0, {}, view_);
        stage_ = RawStage{};  // used up: the region image replaces it
        if (!ok) return false;
        // same exposure as the preview image (measured there from the reduced image)
        const double k = full.meter_scale > 0.0 ? scene_.meter_scale / full.meter_scale : 1.0;
        float* v = full.xyz.data();
        parallel_rows(full.height, [&](int y0, int y1) {
            for (size_t i = size_t(y0) * full.width * 3; i < size_t(y1) * full.width * 3; ++i) v[i] = float(v[i] * k);
        });
        full.meter_scale = scene_.meter_scale;
        // same crop as the preview image, at full resolution
        const Rect fc = output_crop(full.width, full.height, aspect_, zoom_);
        if (fc.w != full.width || fc.h != full.height) {
            crop_rows(full.xyz.data(), full.width, 3, fc);
            full.xyz.resize(size_t(fc.w) * fc.h * 3);
            full.width = fc.w;
            full.height = fc.h;
        }
        full_ = std::move(full);
    }
    if (region_w != detail_rw_ || region_h != detail_rh_) {
        detail_renderer_.reset();
        detail_pass_.reset();
    }
    detail_rw_ = std::min(region_w, full_.width);
    detail_rh_ = std::min(region_h, full_.height);
    return true;
}

bool DarkroomSession::render_detail(const preview::FilmSettings* settings, int x, int y, std::vector<uint8_t>& rgba,
                                    int& ox, int& oy, std::string& error) {
    rgba.resize(size_t(std::max(detail_rw_, 0)) * size_t(std::max(detail_rh_, 0)) * 4);
    return render_detail_into(settings, x, y, rgba.data(), rgba.size(), ox, oy, error);
}

bool DarkroomSession::render_detail_into(const preview::FilmSettings* settings, int x, int y, uint8_t* dst,
                                         size_t capacity, int& ox, int& oy, std::string& error) {
    if (!pass_) return error = "no look set", false;
    if (full_.xyz.empty() || detail_rw_ <= 0) return error = "region not opened", false;
    if (bokeh_.on || !extras_.empty()) return error = "Region not with bokeh or multiple exposure", false;
    if (!detail_renderer_) {
        auto pass = std::make_unique<preview::FilmPass>(dev_.ctx());
        if (!pass->create(tables_, error)) return false;
        set_scene_orientation(*pass, scene_.orientation);
        apply_depth(*pass, true);
        detail_pass_ = std::move(pass);
        detail_renderer_ = std::make_unique<preview::OffscreenRenderer>(dev_.ctx(), *detail_pass_);
        detail_renderer_->set_region(detail_rw_, detail_rh_);
        preview::FilmSettings s0 = detail_pass_->defaults();  // prepasses at the pixel size of the region (set_input)
        s0.um_per_px = detail_um();
        detail_pass_->update(s0);
        if (!detail_renderer_->set_input(full_.xyz, full_.width, full_.height, error)) {
            detail_renderer_.reset();
            detail_pass_.reset();
            return false;
        }
    }
    preview::FilmSettings s = detail_pass_->defaults();
    if (settings) s = with_user_settings(s, *settings);
    s.camera_input = false;
    s.encode_srgb = false;
    // Grain, halation and adjacency effects at the scale of the photo at full resolution (full_ is already cropped)
    s.um_per_px = detail_um();
    set_plate_light(*detail_pass_, s, light_);  // of the whole scene, not of the region
    detail_pass_->update(s);
    return detail_renderer_->render_region_rgba8(x, y, dst, capacity, ox, oy, error);
}

bool Developer::warm_up(const std::string& pack_dir, const std::string& film, const std::string& output,
                        std::string& error) {
    if (!external_ && !own_ready_) return error = "developer not initialized", false;
    const preview::Pack* pk = pack(pack_dir, error);
    if (!pk) return false;
    preview::PreviewTables tables;
    if (!pk->bake(film, output, 5500.0, tables, error, preview::BakeOptions{})) return false;
    preview::FilmPass pass(ctx());
    if (!pass.create(tables, error)) return false;
    preview::FilmSettings s = pass.defaults();
    s.camera_input = false;
    s.encode_srgb = false;
    s.um_per_px = 8.8f;  // like a photo at full resolution: the same passes (halation, adjacency effects)
    pass.update(s);
    preview::OffscreenRenderer renderer(ctx(), pass);
    const int w = 256, h = 192;
    const std::vector<float> grey(size_t(w) * h * 3, 0.18f);
    if (!renderer.set_input(grey, w, h, error)) return false;
    const uint16_t* half = nullptr;
    const bool ok = renderer.render_half(half, error);
    vk::save_pipeline_cache(ctx());  // save compiled shaders for the next start
    return ok;
}

bool Developer::develop(const Request& req, Result& out, std::string& error) {
    if (!external_ && !own_ready_) return error = "developer not initialized", false;
    // Viewfinder diagnostics and quality control (docs/38 §13): development is running, in which phase
    activity::DevelopScope developing;
    out = Result{};
    auto t0 = std::chrono::steady_clock::now();
    Scene scene;
    {
        activity::PhaseScope phase(activity::kRaw, "nlg.dev.raw");
        RawImage raw;
        if (!read_dng(req.dng_path, raw, error)) return false;
        const ViewMeter view{req.view_meter, req.file.zoom > 1.0 ? req.file.zoom : 1.0, req.view_limit};
        if (!develop_scene(raw, req.meter, scene, error, 0, req.meter_region, view)) return false;
    }
    out.raw_ms = ms_since(t0);
    out.width = scene.width;
    out.height = scene.height;
    out.orientation = scene.orientation;
    out.clipped_share = scene.clipped_share;
    out.cct_k = req.cct_k > 0.0 ? req.cct_k : scene.cct;
    const LightGrid light = light_grid(scene.xyz, scene.width, scene.height, req.file.zoom);
#if NLG_BOKEH
    if (req.bokeh.on) {  // Bokeh in the OPTIK slot, before the film (docs/03 §2); pixel size like the film pass
        const auto t_b = std::chrono::steady_clock::now();
        const Rect bc = output_crop(scene.width, scene.height, req.file.aspect, req.file.zoom);
        BokehOptions b = req.bokeh;
        b.aspect = req.file.aspect;  // the depth map covers the crop of the output
        b.zoom = req.file.zoom;
        const float um = float(req.file.format_long_mm * 1000.0 / double(std::max(bc.w, bc.h)));
        activity::PhaseScope phase(activity::kBokeh, "nlg.dev.bokeh");
        if (!apply_bokeh(scene.xyz, scene.width, scene.height, scene.orientation, um, b, error, &ctx())) return false;
        out.bokeh_ms = ms_since(t_b);
        out.raw_ms += out.bokeh_ms;
    }
#endif

    t0 = std::chrono::steady_clock::now();
    const preview::Pack* pk = pack(req.pack_dir, error);
    if (!pk) return false;
    preview::PreviewTables tables;
    if (!pk->bake(req.film, req.output, out.cct_k, tables, error, req.bake)) return false;
    out.status = tables.status;
    out.bake_ms = ms_since(t0);

    t0 = std::chrono::steady_clock::now();
    vk::take_job_stats();  // diagnostics (docs/38 §13): count only the jobs of the film part
    preview::FilmPass pass(ctx());
    if (!pass.create(tables, error)) return false;
    set_scene_orientation(pass, scene.orientation);
    if (!req.depth_path.empty()) {  // depth of the scene for the modules; without it they compute as without a map
        std::vector<float> map;
        int mw = 0, mh = 0;
        std::string depth_error;
        if (!read_scene_depth(req.depth_path, map, mw, mh, depth_error) ||
            !apply_scene_depth(pass, map, mw, mh, scene.width, scene.height, scene.orientation, req.file.aspect,
                               req.file.zoom, depth_error))
            __android_log_print(ANDROID_LOG_WARN, "nlg.develop", "depth of the scene: %s", depth_error.c_str());
    }
    // Weighting (docs/26) as inputs of multi_exposure; NaN (not in the adjustment JSON) = evEach of the block
    const float ev_last = float(req.bake.multi_ev_last), ev_others = float(req.bake.multi_ev_others);
    pass.set_module_inputs("multi_exposure", "ev_last", &ev_last, 1);
    pass.set_module_inputs("multi_exposure", "ev_others", &ev_others, 1);
    if (req.bake.multi_xform) {  // position of the earlier exposure (docs/26 §6), in the image of the scene (before rotating)
        const float m[4] = {float(req.bake.multi_m[0]), float(req.bake.multi_m[1]), float(req.bake.multi_m[2]),
                            float(req.bake.multi_m[3])};
        const float shift[2] = {float(req.bake.multi_t[0]), float(req.bake.multi_t[1])};
        const float size[2] = {float(scene.width), float(scene.height)};
        pass.set_module_inputs("multi_exposure", "matrix", m, 4);
        pass.set_module_inputs("multi_exposure", "shift", shift, 2);
        pass.set_module_inputs("multi_exposure", "image_px", size, 2);
    }
    preview::FilmSettings s = pass.defaults();
    if (req.has_settings) {
        s = with_user_settings(s, req.settings);
        s.frame = req.settings.frame;
    }
    if (req.no_grain && !preview::set_module_param(s, "grain.strength", 0.0f))
        __android_log_print(ANDROID_LOG_ERROR, "nlg.develop", "no_grain: control grain.strength is missing");
    s.camera_input = false;  // scene XYZ from the raw stage
    s.encode_srgb = false;   // linear result, encoding is done on the CPU
    // Grain scale from the film format: long side of the format onto the long side of the crop (09 §3.4). With zoom
    // likewise onto the smaller region: the grain does not get coarser, as with a longer lens (docs/14 §4.4).
    const OutputOptions& oo = req.file;
    const Rect crop = output_crop(scene.width, scene.height, oo.aspect, oo.zoom);
    s.um_per_px = float(oo.format_long_mm * 1000.0 / double(std::max(crop.w, crop.h)));
    // The whole scene is rendered, cropped only afterwards: the vignette relates to the crop (docs/34)
    s.frame_w = float(crop.w) / float(std::max(scene.width, 1));
    s.frame_h = float(crop.h) / float(std::max(scene.height, 1));
    set_plate_light(pass, s, light);
    pass.update(s);
    // Memory (12 M3): scene as fp16 directly into the staging buffer, then free it; result directly as 8 bit
    preview::OffscreenRenderer renderer(ctx(), pass);
    // Film pass in strips of at most kTilePixelsViewfinder (short GPU jobs; for large captures, 12 M3, also less
    // memory: target, adjacency effects and Mackie lines only at strip size)
    // Always the strip height for a running viewfinder, also if it is not running yet: the height is fixed for the whole
    // photo, and the viewfinder may start meanwhile (gallery or leftovers develop, then the camera opens). Without the
    // viewfinder the strips do not wait (yield_to_viewfinder), the image does not depend on the height.
    const bool vf_tiles = req.tile_rows <= 0;
    renderer.set_tile_rows(vf_tiles ? viewfinder_tile_rows(scene.width) : req.tile_rows);
    const auto t_up = std::chrono::steady_clock::now();
    {
        activity::PhaseScope phase(activity::kUpload, "nlg.dev.upload");
        if (!renderer.set_input(scene.xyz, scene.width, scene.height, error)) return false;
    }
    out.upload_ms = ms_since(t_up);
    const vk::JobStats upload_jobs = vk::take_job_stats();  // tables of the film and copy of the scene
    out.tiles = renderer.tile_count();
    std::vector<float>().swap(scene.xyz);
    for (const std::string& path : req.exposures) {  // multiple exposure: add up further partial exposures
        activity::PhaseScope phase(activity::kRaw, "nlg.dev.raw");
        RawImage extra_raw;
        Scene extra;
        if (!read_dng(path, extra_raw, error) || !develop_scene(extra_raw, req.meter, extra, error)) return false;
        extra_raw = RawImage{};
        if (extra.orientation != scene.orientation) return error = "further exposure: different orientation", false;
        if (preview::burst_shares_meter(pass)) match_burst_frame(extra, scene, pass);
        if (!renderer.add_exposure(extra.xyz, extra.width, extra.height, error, int(req.exposures.size()) + 1)) return false;
    }
    const bool plain = oo.format == OutputFormat::Rgba8 && oo.aspect <= 0.0 && oo.megapixels <= 0.0 && oo.zoom <= 1.0;
    const auto t_gpu = std::chrono::steady_clock::now();
    const uint16_t* half = nullptr;
    {
        activity::PhaseScope phase(activity::kFilmGpu, "nlg.dev.film");
        if (!renderer.render_half(half, error)) return false;
    }
    out.gpu_ms = ms_since(t_gpu);
    {  // Diagnostics (docs/38 §13): the longest GPU job stops the viewfinder the longest
        const vk::JobStats jobs = vk::take_job_stats();
        std::vector<double> sm = renderer.stripe_ms();
        std::sort(sm.begin(), sm.end());
        __android_log_print(ANDROID_LOG_INFO, "nlg.develop",
                            "GPU jobs: upload %.0f ms (creation %.0f ms, longest job %.1f ms %s); "
                            "Film %d jobs (over 50 ms: %d), total %.0f ms, longest %.1f ms (%s); "
                            "%zu strips of %d rows (margin %d), GPU median %.1f ms, longest %.1f ms",
                            out.upload_ms, renderer.setup_ms(), upload_jobs.max_ms, upload_jobs.max_label, jobs.count,
                            jobs.over_50ms, jobs.total_ms, jobs.max_ms, jobs.max_label, sm.size(),
                            renderer.tile_height() - 2 * renderer.tile_margin(), renderer.tile_margin(),
                            sm.empty() ? 0.0 : sm[sm.size() / 2], sm.empty() ? 0.0 : sm.back());
    }
    if (vf_tiles) learn_stripes(renderer, scene.width);
    renderer.release_gpu_inputs();  // only the readback buffer is read from here on (docs/49 DEV-04)
    if (plain) {
        if (!renderer.encode_rgba8(out.rgba, req.keep_linear ? &out.linear : nullptr)) return error = "no result", false;
    } else {  // Output stage: crop, upright, downscale, color space, encode
        int ow = 0, oh = 0;
        std::vector<uint8_t>& dst = oo.format == OutputFormat::Rgba8 ? out.rgba : out.encoded;
        if (!encode_output(half, out.width, out.height, out.orientation, oo, dst, ow, oh, error)) return false;
        out.width = ow;
        out.height = oh;
        out.orientation = 1;
    }
    out.render_ms = ms_since(t0);
    return true;
}

}  // namespace nlg::develop
