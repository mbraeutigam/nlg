// C interface of the viewfinder (include/nlg/nlg.h).
#include <algorithm>
#include <atomic>
#include <cstring>
#include <android/hardware_buffer.h>
#include <cstdio>
#include <exception>
#include <mutex>
#include <memory>
#include <new>
#include <string>
#include <utility>

#include "core/api_util.h"
#include "util/activity.h"
#include "film/film_settings_convert.h"
#include "nlg/nlg.h"
#include "film/bake_cache.h"
#include "film/pack.h"
#include "film/tables.h"
#include "viewfinder/viewfinder.h"
#include "vk/context.h"

struct nlg_viewfinder {
    nlg::vk::Context vk;
    std::unique_ptr<nlg::viewfinder::Viewfinder> vf;
    // Last opened pack (base stays loaded, films and outputs are read per call). Pack::bake is
    // const without mutable state: prebaking and real baking may run at the same time.
    std::shared_ptr<const nlg::preview::Pack> pack;
    std::string pack_dir;
    std::mutex pack_mutex;
    // Baked tables of the last selection and of the prebaked neighbors (docs/17 §4.3)
    nlg::preview::BakeCache cache{6};
    std::atomic<uint64_t> cache_hits{0}, cache_misses{0};
};

namespace {
using nlg::api::copy_text;

// Report exceptions (out of memory, errors reading the packs) as errors instead of letting them run through JNI: there
// std::terminate ended the app. Without an exception try/catch costs nothing, not even per viewfinder frame.
template <class F>
nlg_result guarded(char* message, int message_size, F&& f) {
    try {
        return f();
    } catch (const std::bad_alloc&) {
        copy_text("not enough memory", message, message_size);
        return NLG_ERROR_INVALID;
    } catch (const std::exception& e) {
        copy_text(std::string("internal error: ") + e.what(), message, message_size);
        return NLG_ERROR_INVALID;
    }
}

std::string text_of(const char* s) { return s ? std::string(s) : std::string(); }

std::string pack_key(const nlg_look& l) {
    return nlg::preview::bake_key(l.pack_dir, l.film, l.output, l.cct_k, l.exposure_index, text_of(l.filters),
                                    text_of(l.aging), l.cross != 0, text_of(l.adjust));
}

// Required fields of a look for the viewfinder.
bool valid(const nlg_look* l) { return l && l->pack_dir && l->film && l->output; }

// Tables from the cache or freshly baked (then stored there). hit: whether they came without baking of their own.
// If another call (e.g. prebaking) is baking the same key, this one waits for its result.
bool pack_tables(nlg_viewfinder* v, const nlg_look& l, std::shared_ptr<const nlg::preview::PreviewTables>& out, bool& hit,
                 std::string& error) {
    const std::string key = pack_key(l);
    const char* pack_dir = l.pack_dir;
    const char* filters = l.filters;
    out = v->cache.get_or_bake(key, [&](std::string& err) -> std::shared_ptr<const nlg::preview::PreviewTables> {
        std::shared_ptr<const nlg::preview::Pack> pack;
        {
            std::lock_guard<std::mutex> lock(v->pack_mutex);
            if (!v->pack || v->pack_dir != pack_dir) {
                auto opened = std::make_shared<nlg::preview::Pack>();
                if (!opened->open(pack_dir, err)) return nullptr;
                v->pack = std::move(opened);
                v->pack_dir = pack_dir;
                v->cache.clear();
            }
            pack = v->pack;
        }
        nlg::preview::BakeOptions options;
        options.exposure_index = l.exposure_index;
        options.filters = nlg::api::split_list(filters);
        if (l.aging) options.aging = l.aging;
        options.cross = l.cross != 0;
        if (l.adjust && !nlg::preview::parse_adjust(l.adjust, options, err)) return nullptr;
        auto tables = std::make_shared<nlg::preview::PreviewTables>();
        if (!pack->bake(l.film, l.output, l.cct_k, *tables, err, options)) return nullptr;
        return tables;
    }, hit, error);
    return out != nullptr;
}
}  // namespace

extern "C" {

nlg_result nlg_viewfinder_create(nlg_viewfinder** out, char* message, int message_size) {
    return guarded(message, message_size, [&]() -> nlg_result {
        if (!out) return NLG_ERROR_INVALID;
        *out = nullptr;
        std::unique_ptr<nlg_viewfinder> v(new (std::nothrow) nlg_viewfinder());
        if (!v) return NLG_ERROR_INVALID;
        std::string error;
        nlg::vk::ContextOptions options;
        options.display = true;
        options.cache_name = "viewfinder";
        if (!nlg::vk::create_context(v->vk, error, options)) {
            copy_text(error, message, message_size);
            return NLG_ERROR_VULKAN;
        }
        try {
            v->vf = std::make_unique<nlg::viewfinder::Viewfinder>(v->vk);
        } catch (...) {
            nlg::vk::destroy_context(v->vk);  // like nlg_viewfinder_destroy, so nothing is left behind
            throw;
        }
        copy_text("ok", message, message_size);
        *out = v.release();
        return NLG_OK;
    });
}

void nlg_viewfinder_destroy(nlg_viewfinder* v) {
    if (!v) return;
    v->vf.reset();
    nlg::vk::destroy_context(v->vk);
    delete v;
}

nlg_result nlg_viewfinder_attach(nlg_viewfinder* v, ANativeWindow* window, char* message, int message_size) {
    return guarded(message, message_size, [&]() -> nlg_result {
        if (!v || !window) return NLG_ERROR_INVALID;
        std::string error;
        if (!v->vf->attach(window, error)) {
            copy_text(error, message, message_size);
            return NLG_ERROR_VULKAN;
        }
        return NLG_OK;
    });
}

void nlg_viewfinder_detach(nlg_viewfinder* v) {
    if (v) v->vf->detach();
}

void nlg_viewfinder_set_orientation(nlg_viewfinder* v, int rotation_degrees, int mirror) {
    if (v) v->vf->set_orientation(rotation_degrees, mirror != 0);
}

nlg_result nlg_viewfinder_frame(nlg_viewfinder* v, AHardwareBuffer* buffer, int64_t timestamp_ns, char* message,
                                    int message_size) {
    return guarded(message, message_size, [&]() -> nlg_result {
        if (!v || !buffer) return NLG_ERROR_INVALID;
        std::string error;
        if (!v->vf->frame(buffer, timestamp_ns, error)) {
            copy_text(error, message, message_size);
            return NLG_ERROR_VULKAN;
        }
        return NLG_OK;
    });
}

void nlg_viewfinder_note_camera(nlg_viewfinder* v, uint64_t dropped, uint64_t requests) {
    if (v) v->vf->note_camera(dropped, requests);
}

nlg_result nlg_viewfinder_get_stats(const nlg_viewfinder* v, nlg_viewfinder_stats* out) {
    if (!v || !out) return NLG_ERROR_INVALID;
    const auto s = v->vf->stats();
    out->frames = s.frames;
    out->dropped = s.dropped;
    out->last_ms = s.last_ms;
    out->mean_ms = s.mean_ms;
    out->fps = s.fps;
    out->buffer_width = s.buffer_width;
    out->buffer_height = s.buffer_height;
    out->surface_width = s.surface_width;
    out->surface_height = s.surface_height;
    out->external_format = s.external_format;
    out->vk_format = s.vk_format;
    out->film_active = s.film_active ? 1 : 0;
    out->crossfade_frames = s.crossfade_frames;
    out->film_changes = s.film_changes;
    out->prebake_hits = v->cache_hits.load();
    out->prebake_misses = v->cache_misses.load();
    out->slow_frames = s.slow_frames;
    out->late_frames = s.late_frames;
    out->develop_active = nlg::activity::developing();
    out->develop_started = nlg::activity::develop_started();
    copy_text(s.last_error, out->last_error, sizeof(out->last_error));
    out->p50_ms = s.p50_ms;
    out->p95_ms = s.p95_ms;
    out->gpu_meter_ms = s.gpu_meter_ms;
    out->gpu_pre_ms = s.gpu_pre_ms;
    out->gpu_film_ms = s.gpu_film_ms;
    return NLG_OK;
}

void nlg_viewfinder_clear_film(nlg_viewfinder* v) {
    if (!v) return;
    nlg::api::guarded_quiet([&] {
        std::string error;
        v->vf->set_film(nullptr, error);
    });
}

nlg_result nlg_viewfinder_set_film_pack(nlg_viewfinder* v, const nlg_look* look, char* message, int message_size) {
    return guarded(message, message_size, [&]() -> nlg_result {
        if (!v || !valid(look)) return NLG_ERROR_INVALID;
        std::string error;
        std::shared_ptr<const nlg::preview::PreviewTables> tables;
        bool hit = false;
        if (!pack_tables(v, *look, tables, hit, error) ||
            !v->vf->set_film(tables.get(), error)) {
            copy_text(error, message, message_size);
            return NLG_ERROR_INVALID;
        }
        (hit ? v->cache_hits : v->cache_misses)++;
        return NLG_OK;
    });
}

nlg_result nlg_viewfinder_prebake_film_pack(nlg_viewfinder* v, const nlg_look* look, char* message, int message_size) {
    return guarded(message, message_size, [&]() -> nlg_result {
        if (!v || !valid(look)) return NLG_ERROR_INVALID;
        std::string error;
        std::shared_ptr<const nlg::preview::PreviewTables> tables;
        bool hit = false;
        if (!pack_tables(v, *look, tables, hit, error)) {
            copy_text(error, message, message_size);
            return NLG_ERROR_INVALID;
        }
        return NLG_OK;
    });
}

int nlg_viewfinder_film_pack_ready(const nlg_viewfinder* v, const nlg_look* look) {
    if (!v || !valid(look)) return 0;
    return v->cache.contains(pack_key(*look)) ? 1 : 0;
}

void nlg_viewfinder_clear_prebaked(nlg_viewfinder* v) {
    if (v) v->cache.clear();
}

void nlg_viewfinder_set_film_settings(nlg_viewfinder* v, const nlg_film_settings* in) {
    if (!v || !in) return;
    auto s = v->vf->film_settings();  // fields without a counterpart in the C struct are preserved
    nlg::core::apply_settings(*in, s);
    v->vf->set_film_settings(s);
}

void nlg_viewfinder_set_hq_preview(nlg_viewfinder* v, int on) {
    if (v) v->vf->set_hq_preview(on != 0);
}

void nlg_viewfinder_set_frame_aspect(nlg_viewfinder* v, double aspect) {
    if (v) v->vf->set_frame_aspect(aspect);
}

void nlg_viewfinder_capture_exposure(nlg_viewfinder* v) {
    if (v) v->vf->capture_exposure();
}

void nlg_viewfinder_clear_exposures(nlg_viewfinder* v) {
    if (v) v->vf->clear_exposures();
}

int nlg_viewfinder_exposure_count(const nlg_viewfinder* v) { return v ? v->vf->exposure_count() : 0; }

double nlg_viewfinder_meter(const nlg_viewfinder* v) { return v ? v->vf->meter() : 0.0; }
double nlg_viewfinder_lift_need(const nlg_viewfinder* v) { return v ? v->vf->lift_need() : 0.0; }

void nlg_viewfinder_set_frame_exposure(nlg_viewfinder* v, int64_t timestamp_ns, double exposure, double comp_ev) {
    if (v) v->vf->set_frame_exposure(timestamp_ns, exposure, comp_ev);
}

void nlg_viewfinder_calib_raw(nlg_viewfinder* v, int64_t timestamp_ns, const float* camera_rgb, int w, int h,
                              const double cm1[9], const double cm2[9], const double cc1[9], const double cc2[9],
                              int illuminant1, int illuminant2, const double neutral[3]) {
    if (!v) return;
    try {  // creates a grid of size w × h; without memory only this measurement is dropped
        v->vf->calib_raw(timestamp_ns, camera_rgb, w, h, cm1, cm2, cc1, cc2, illuminant1, illuminant2, neutral);
    } catch (const std::exception&) {
    }
}

void nlg_viewfinder_calib_reset(nlg_viewfinder* v) {
    if (v) v->vf->calib_reset();
}

void nlg_viewfinder_set_detect_rate(nlg_viewfinder* v, double hz) {
    if (v) v->vf->set_detect_rate(hz);
}

int nlg_viewfinder_take_detect_frame(nlg_viewfinder* v, uint8_t* rgb, int capacity, int* width, int* height) {
    if (!v || !rgb || !width || !height) return 0;
    std::vector<uint8_t> px;
    int w = 0, h = 0;
    try {  // without memory, simply no image for detection
        if (!v->vf->take_detect_frame(px, w, h) || px.size() > size_t(capacity) || px.empty()) return 0;
    } catch (const std::exception&) {
        return 0;
    }
    std::memcpy(rgb, px.data(), px.size());
    *width = w;
    *height = h;
    return 1;
}

void nlg_viewfinder_set_scene_depth(nlg_viewfinder* v, const float* depth, int w, int h) {
    if (!v) return;
    std::vector<float> d;
    const int64_t n = depth && w > 0 && h > 0 ? int64_t(w) * h : 0;
    try {  // without memory, simply no depth
        if (n > 0 && n <= (int64_t(1) << 24)) d.assign(depth, depth + n);
    } catch (const std::exception&) {
        d.clear();
    }
    const bool any = !d.empty();  // before the move: the order of the arguments is unspecified
    v->vf->set_scene_depth(std::move(d), any ? w : 0, any ? h : 0);
}

#if NLG_BOKEH
void nlg_viewfinder_set_bokeh(nlg_viewfinder* v, int on, const float* lens, const float* depth, int w, int h,
                              float focus_u, float focus_v) {
    if (!v) return;
    nlg::preview::ViewBokehParams p;
    p.on = on != 0 && lens;
    if (p.on) {
        p.f_number = lens[0];
        p.focal_mm = lens[1];
        p.near_m = lens[2];
        p.blades = int(lens[3]);
        p.roundness = lens[4];
        p.ring = lens[5];
        p.soft = lens[6];
        p.spherical = lens[7];
        p.lca_um = lens[8];
        p.blade_curvature = lens[9];
        p.squeeze = lens[10] >= 1.0f ? lens[10] : 1.0f;
        p.apodization = lens[11];
        p.onion_amount = lens[12];
        p.onion_rings = lens[13];
        p.mask = int(lens[14]);
        p.mask_a = lens[15];
        p.mask_b = lens[16];
        p.mask_angle_deg = lens[17];
        p.split_diopter = lens[18];
        p.split_angle_deg = lens[19];
        p.split_pos = lens[20];
        p.split_width = lens[21];
        p.orientation = int(lens[22]);
        p.rotation_deg = lens[23];
        p.blade_skew = lens[24];
        p.ring_power = lens[25] >= 1.0f ? lens[25] : 6.0f;
        p.core_amount = lens[26];
        p.skew = lens[27];
        p.skew_angle_deg = lens[28];
        p.spherical_chroma = lens[29];
        p.split_band = lens[30];
        p.mask_c = lens[31];
        if (depth && w > 0 && h > 0) {
            try {  // depth map from the app; without memory the viewfinder stays without bokeh
                p.depth.assign(depth, depth + size_t(w) * size_t(h));
            } catch (const std::bad_alloc&) {
                return;
            }
            p.depth_w = w;
            p.depth_h = h;
        }
        p.focus_u = focus_u;
        p.focus_v = focus_v;
    }
    v->vf->set_bokeh(std::move(p));
}
#endif

nlg_result nlg_viewfinder_set_module_inputs(nlg_viewfinder* v, const char* module, const char* input,
                                            const float* values, int n) {
    if (!v || !module || !input || !values) return NLG_ERROR_INVALID;
    return guarded(nullptr, 0, [&]() -> nlg_result {
        return v->vf->set_module_inputs(module, input, values, n) ? NLG_OK : NLG_ERROR_INVALID;
    });
}

nlg_result nlg_viewfinder_get_film_settings(const nlg_viewfinder* v, nlg_film_settings* out) {
    if (!v || !out) return NLG_ERROR_INVALID;
    *out = nlg::core::from_settings(v->vf->film_settings());
    return NLG_OK;
}

nlg_result nlg_viewfinder_set_ghost_rgba(nlg_viewfinder* v, const uint8_t* rgba, int width, int height) {
    if (!v || !rgba || width <= 0 || height <= 0) return NLG_ERROR_INVALID;
    AHardwareBuffer_Desc d{};
    d.width = uint32_t(width);
    d.height = uint32_t(height);
    d.layers = 1;
    d.format = AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM;
    d.usage = AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE | AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN;
    AHardwareBuffer* b = nullptr;
    if (AHardwareBuffer_allocate(&d, &b) != 0 || !b) return NLG_ERROR_INVALID;
    AHardwareBuffer_describe(b, &d);
    void* dst = nullptr;
    if (AHardwareBuffer_lock(b, AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN, -1, nullptr, &dst) != 0 || !dst) {
        AHardwareBuffer_release(b);
        return NLG_ERROR_INVALID;
    }
    for (int y = 0; y < height; ++y)
        std::memcpy(static_cast<uint8_t*>(dst) + size_t(y) * d.stride * 4, rgba + size_t(y) * width * 4, size_t(width) * 4);
    AHardwareBuffer_unlock(b, nullptr);
    const bool ok = nlg::api::guarded_quiet([&] { v->vf->set_ghost(b); });
    AHardwareBuffer_release(b);  // the viewfinder holds its own reference
    return ok ? NLG_OK : NLG_ERROR_INVALID;
}

}  // extern "C"
