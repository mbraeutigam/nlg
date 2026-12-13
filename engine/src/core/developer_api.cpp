// C interface of the development (include/nlg/nlg.h, docs/12 M3).
#include <android/log.h>

#include <algorithm>
#include <cstdio>
#include <cstring>
#include <exception>
#include <map>
#include <memory>
#include <new>
#include <string>
#include <vector>

#include "core/api_util.h"
#include "film/film_settings_convert.h"
#include "develop/develop.h"
#include "develop/icc.h"
#include "develop/merge.h"
#include "util/activity.h"
#include "util/json.h"
#include "util/parallel.h"
#include "vk/context.h"
#include "nlg/nlg.h"
#include "develop/bokeh.h"

struct nlg_developer {
    nlg::develop::Developer dev;
    nlg::develop::Result last;
};

struct nlg_darkroom {
    explicit nlg_darkroom(nlg::develop::Developer& d) : session(d), ctx(d.ctx()) {}
    nlg::develop::DarkroomSession session;
    const nlg::vk::Context& ctx;  // of the developer; lost/hung after a device loss
};

namespace {
// Without NLG_BOKEH an entry "bokeh" has no effect
bool read_bokeh(const char* adjust, nlg::develop::BokehOptions& out, std::string& error) {
#if NLG_BOKEH
    return nlg::develop::parse_bokeh(adjust, out, error);
#else
    (void)adjust;
    (void)out;
    (void)error;
    return true;
#endif
}

using nlg::api::copy_text;
using nlg::api::split_list;

// Error of a call on the GPU: NLG_ERROR_DEVICE_LOST with the prefix "device lost: " if the Vulkan device is lost
// (the app recreates the developer on it), otherwise `other`. A lost device stays lost: the calls check it first and
// fail before their CPU work (raw decoding).
nlg_result fail(const nlg::vk::Context& ctx, const std::string& error, char* message, int message_size,
                nlg_result other = NLG_ERROR_INVALID) {
    if (!ctx.lost) return copy_text(error, message, message_size), other;
    copy_text("device lost: " + error, message, message_size);
    return NLG_ERROR_DEVICE_LOST;
}
}  // namespace

// Report out-of-memory (very large or crafted files) and other exceptions as errors instead of letting them run
// through JNI: there std::terminate ended the app
template <class F>
nlg_result guarded(char* message, int message_size, F&& f) {
    try {
        return f();
    } catch (const std::bad_alloc&) {
        copy_text("not enough memory for this image", message, message_size);
        return NLG_ERROR_INVALID;
    } catch (const std::exception& e) {
        copy_text(std::string("internal error: ") + e.what(), message, message_size);
        return NLG_ERROR_INVALID;
    }
}

extern "C" {

nlg_result nlg_developer_create(nlg_developer** out, char* message, int message_size) {
    return guarded(message, message_size, [&]() -> nlg_result {
        if (!out) return NLG_ERROR_INVALID;
        *out = nullptr;
        std::unique_ptr<nlg_developer> d(new (std::nothrow) nlg_developer());
        if (!d) return NLG_ERROR_INVALID;
        std::string error;
        if (!d->dev.init(error)) {
            copy_text(error, message, message_size);
            return NLG_ERROR_VULKAN;
        }
        *out = d.release();
        return NLG_OK;
    });
}

void nlg_developer_destroy(nlg_developer* d) {
    // Hung GPU: the device may still run a job; destroying it (vkDeviceWaitIdle, vkDestroyDevice) could block or crash.
    // Leak the developer instead (rare, once per hang).
    if (d && d->dev.ctx().hung) return;
    delete d;
}

nlg_result nlg_developer_warm_up(nlg_developer* d, const char* pack_dir, const char* film, const char* output,
                                 char* message, int message_size) {
    return guarded(message, message_size, [&]() -> nlg_result {
        if (!d || !pack_dir || !film || !output) return NLG_ERROR_INVALID;
        if (d->dev.ctx().lost) return fail(d->dev.ctx(), "Vulkan device lost", message, message_size);
        std::string error;
        if (!d->dev.warm_up(pack_dir, film, output, error))
            return fail(d->dev.ctx(), error, message, message_size, NLG_ERROR_VULKAN);
        return NLG_OK;
    });
}

nlg_result nlg_develop(nlg_developer* d, const nlg_develop_request* in, nlg_develop_info* info, char* message,
                           int message_size) {
    return guarded(message, message_size, [&]() -> nlg_result {
        if (!d || !in || !in->dng_path || !in->look.pack_dir || !in->look.film || !in->look.output) return NLG_ERROR_INVALID;
        if (d->dev.ctx().lost) return fail(d->dev.ctx(), "Vulkan device lost", message, message_size);
        const nlg_look& look = in->look;
        nlg::develop::Request req;
        req.dng_path = in->dng_path;
        req.pack_dir = look.pack_dir;
        req.film = look.film;
        req.output = look.output;
        req.bake.filters = split_list(look.filters);
        if (look.aging) req.bake.aging = look.aging;
        req.bake.cross = look.cross != 0;
        req.bake.exposure_index = look.exposure_index;
        if (look.adjust) {
            std::string error;
            if (!nlg::preview::parse_adjust(look.adjust, req.bake, error)) {
                copy_text(error, message, message_size);
                return NLG_ERROR_INVALID;
            }
            if (!read_bokeh(look.adjust, req.bokeh, error)) {  // {"bokeh": {…}} (docs/35 K6)
                copy_text(error, message, message_size);
                return NLG_ERROR_INVALID;
            }
            nlg::json::Value v;  // Multiple exposure from the app: {"exposures": ["…/a.dng", …]}
            if (*look.adjust && nlg::json::parse(look.adjust, v, error)) {
                for (const auto& e : v["exposures"].array) req.exposures.push_back(e.str());
                req.depth_path = v["depth"].str();  // depth map of the scene for the modules: {"depth": "…/a.depth"}
            }
        }
        req.cct_k = look.cct_k;
        switch (in->output_format) {
            case 1: req.file.format = nlg::develop::OutputFormat::Jpeg; break;
            case 2: req.file.format = nlg::develop::OutputFormat::Tiff16; break;
            case 3: req.file.format = nlg::develop::OutputFormat::Jxl; break;
            case 4: req.file.format = nlg::develop::OutputFormat::RgbaFile; break;
            default: req.file.format = nlg::develop::OutputFormat::Rgba8; break;
        }
        req.file.space = in->color_space == 1 ? nlg::develop::OutputSpace::DisplayP3 : nlg::develop::OutputSpace::Srgb;
        req.file.aspect = in->aspect;
        req.file.zoom = in->zoom > 1.0 ? in->zoom : 1.0;
        req.file.format_long_mm = in->format_long_mm > 0 ? in->format_long_mm : 36.0;
        req.file.megapixels = in->megapixels;
        req.file.frame_long = in->frame_long;
        req.file.frame_short = in->frame_short;
        req.file.quality = in->quality > 0 ? in->quality : 95;
        req.file.subsampling420 = in->subsampling420 != 0;
        if (in->exif && in->exif_size) req.file.exif.assign(in->exif, in->exif + in->exif_size);
        req.meter_region = {in->meter_region[0], in->meter_region[1], in->meter_region[2], in->meter_region[3]};
        req.view_meter = in->view_meter;
        req.view_limit = in->view_limit != 0;
        req.meter = in->meter == 1 ? nlg::develop::Meter::Spot
                    : in->meter == 2 ? nlg::develop::Meter::Average : nlg::develop::Meter::Center;
        if (in->settings) {
            req.has_settings = true;
            req.settings = nlg::core::to_settings(*in->settings);
        }
        std::string error;
        d->last = nlg::develop::Result{};
        const nlg::develop::ScopedLowPriority low;  // viewfinder and UI first (docs/38 §13)
        if (!d->dev.develop(req, d->last, error)) return fail(d->dev.ctx(), error, message, message_size);
        d->last.linear.clear();
        d->last.linear.shrink_to_fit();
        if (info) {
            info->width = d->last.width;
            info->height = d->last.height;
            info->orientation = d->last.orientation;
            info->cct_k = d->last.cct_k;
            info->clipped_share = d->last.clipped_share;
            info->raw_ms = d->last.raw_ms;
            info->bake_ms = d->last.bake_ms;
            info->render_ms = d->last.render_ms;
            info->encoded_size = d->last.encoded.size();
            copy_text(d->last.status, info->status, sizeof(info->status));
        }
        return NLG_OK;
    });
}

nlg_result nlg_darkroom_open(nlg_developer* d, const char* dng_path, int max_size, int meter, double view_meter,
                                 int view_limit, double zoom, double aspect, double format_long_mm, nlg_darkroom** out,
                                 char* message, int message_size) {
    return guarded(message, message_size, [&]() -> nlg_result {
        if (!d || !dng_path || !out) return NLG_ERROR_INVALID;
        *out = nullptr;
        if (d->dev.ctx().lost) return fail(d->dev.ctx(), "Vulkan device lost", message, message_size);
        std::unique_ptr<nlg_darkroom> r(new (std::nothrow) nlg_darkroom(d->dev));  // frees on exception in open
        if (!r) return NLG_ERROR_INVALID;
        std::string error;
        const auto m = meter == 1 ? nlg::develop::Meter::Spot
                       : meter == 2 ? nlg::develop::Meter::Average : nlg::develop::Meter::Center;
        const double z = zoom > 1.0 ? zoom : 1.0;
        if (!r->session.open(dng_path, max_size, m, error, nlg::develop::ViewMeter{view_meter, z, view_limit != 0}, aspect > 0.0 ? aspect : 0.0,
                             z, format_long_mm > 0.0 ? format_long_mm : 36.0)) {
            if (d->dev.ctx().hung) (void)r.release();  // hung GPU: leak, as nlg_darkroom_close
            return fail(d->dev.ctx(), error, message, message_size);
        }
        *out = r.release();
        return NLG_OK;
    });
}

void nlg_darkroom_close(nlg_darkroom* r) {
    if (r && r->ctx.hung) return;  // hung GPU: leak, as nlg_developer_destroy
    delete r;
}

int nlg_darkroom_set_format(nlg_darkroom* r, double aspect, double format_long_mm) {
    if (!r || r->ctx.lost) return 0;
    return r->session.set_format(aspect > 0.0 ? aspect : 0.0, format_long_mm > 0.0 ? format_long_mm : 36.0) ? 1 : 0;
}

nlg_result nlg_darkroom_set_look(nlg_darkroom* r, const nlg_look* look, char* message, int message_size) {
    return guarded(message, message_size, [&]() -> nlg_result {
        if (!r || !look || !look->pack_dir || !look->film || !look->output) return NLG_ERROR_INVALID;
        if (r->ctx.lost) return fail(r->ctx, "Vulkan device lost", message, message_size);
        nlg::preview::BakeOptions opt;
        opt.filters = split_list(look->filters);
        if (look->aging) opt.aging = look->aging;
        opt.cross = look->cross != 0;
        opt.exposure_index = look->exposure_index;
        std::string error;
        nlg::develop::BokehOptions bokeh;
        const char* adjust = look->adjust;
        if (adjust && (!nlg::preview::parse_adjust(adjust, opt, error) || !read_bokeh(adjust, bokeh, error))) {
            copy_text(error, message, message_size);
            return NLG_ERROR_INVALID;
        }
        {  // Depth map of the scene for the modules ({"depth": "…/a.depth"}); a broken map only leaves the depth out
            nlg::json::Value v;
            std::string depth_error;
            const std::string depth = adjust && *adjust && nlg::json::parse(adjust, v, depth_error) ? v["depth"].str() : "";
            if (!r->session.set_scene_depth(depth, depth_error))
                __android_log_print(ANDROID_LOG_WARN, "nlg.develop", "depth of the scene: %s", depth_error.c_str());
        }
        if (!r->session.set_look(look->pack_dir, look->film, look->output, look->cct_k, opt, error, bokeh))
            return fail(r->ctx, error, message, message_size);
        return NLG_OK;
    });
}

nlg_result nlg_darkroom_get_info(const nlg_darkroom* r, nlg_darkroom_info* info) {
    if (!r || !info) return NLG_ERROR_INVALID;
    return guarded(nullptr, 0, [&]() -> nlg_result {
        const auto& sc = r->session.scene();
        info->width = r->session.width();
        info->height = r->session.height();
        info->scene_width = sc.width;
        info->scene_height = sc.height;
        info->orientation = sc.orientation;
        info->measured_cct_k = sc.cct;
        info->look_cct_k = r->session.look_cct();
        copy_text(r->session.status(), info->status, sizeof(info->status));
        return NLG_OK;
    });
}

nlg_result nlg_darkroom_get_defaults(const nlg_darkroom* r, nlg_film_settings* out) {
    if (!r || !out) return NLG_ERROR_INVALID;
    return guarded(nullptr, 0, [&]() -> nlg_result {
        *out = nlg::core::from_settings(r->session.defaults());
        return NLG_OK;
    });
}

nlg_result nlg_darkroom_render(nlg_darkroom* r, const nlg_film_settings* settings, uint8_t* dst, size_t capacity,
                                   char* message, int message_size) {
    return guarded(message, message_size, [&]() -> nlg_result {
        if (!r || !dst) return NLG_ERROR_INVALID;
        if (r->ctx.lost) return fail(r->ctx, "Vulkan device lost", message, message_size);
        std::string error;
        nlg::preview::FilmSettings s;
        if (settings) s = nlg::core::to_settings(*settings);
        // encoded directly into dst; the session checks the capacity before drawing ("buffer too small")
        if (!r->session.render_into(settings ? &s : nullptr, false, dst, capacity, error))
            return fail(r->ctx, error, message, message_size);
        return NLG_OK;
    });
}

nlg_result nlg_darkroom_open_detail(nlg_darkroom* r, int region_w, int region_h, int size[4], char* message,
                                    int message_size) {
    return guarded(message, message_size, [&]() -> nlg_result {
        if (!r || !size || region_w <= 0 || region_h <= 0) return NLG_ERROR_INVALID;
        if (r->ctx.lost) return fail(r->ctx, "Vulkan device lost", message, message_size);
        std::string error;
        if (!r->session.open_detail(region_w, region_h, error)) return fail(r->ctx, error, message, message_size);
        size[0] = r->session.detail_width();
        size[1] = r->session.detail_height();
        size[2] = r->session.detail_region_width();
        size[3] = r->session.detail_region_height();
        return NLG_OK;
    });
}

nlg_result nlg_darkroom_render_detail(nlg_darkroom* r, const nlg_film_settings* settings, int x, int y, uint8_t* dst,
                                      size_t capacity, int origin[2], char* message, int message_size) {
    return guarded(message, message_size, [&]() -> nlg_result {
        if (!r || !dst || !origin) return NLG_ERROR_INVALID;
        if (r->ctx.lost) return fail(r->ctx, "Vulkan device lost", message, message_size);
        std::string error;
        nlg::preview::FilmSettings s;
        if (settings) s = nlg::core::to_settings(*settings);
        // drawn directly into dst; the renderer checks the capacity before drawing ("buffer too small")
        if (!r->session.render_detail_into(settings ? &s : nullptr, x, y, dst, capacity, origin[0], origin[1], error))
            return fail(r->ctx, error, message, message_size);
        return NLG_OK;
    });
}

nlg_result nlg_developer_encoded(const nlg_developer* d, const uint8_t** data, size_t* size) {
    if (!d || !data || !size || d->last.encoded.empty()) return NLG_ERROR_INVALID;
    *data = d->last.encoded.data();
    *size = d->last.encoded.size();
    return NLG_OK;
}

void nlg_developer_release_encoded(nlg_developer* d) {
    if (d) std::vector<uint8_t>().swap(d->last.encoded);
}

nlg_result nlg_developer_copy_rgba(nlg_developer* d, uint8_t* dst, size_t capacity) {
    if (!d || !dst || capacity < d->last.rgba.size() || d->last.rgba.empty()) return NLG_ERROR_INVALID;
    std::memcpy(dst, d->last.rgba.data(), d->last.rgba.size());
    d->last.rgba.clear();
    d->last.rgba.shrink_to_fit();
    return NLG_OK;
}

nlg_result nlg_scene_cct(const double cm1[9], const double cm2[9], const double cc1[9], const double cc2[9],
                             int illuminant1, int illuminant2, const double neutral[3], double* cct) {
    if (!cm1 || !neutral || !cct) return NLG_ERROR_INVALID;
    return guarded(nullptr, 0, [&]() -> nlg_result {
        std::map<int, std::vector<double>> tags;
        tags[50721].assign(cm1, cm1 + 9);
        if (cm2) tags[50722].assign(cm2, cm2 + 9);
        if (cc1) tags[50723].assign(cc1, cc1 + 9);
        if (cc2) tags[50724].assign(cc2, cc2 + 9);
        tags[50778] = {double(illuminant1)};
        tags[50779] = {double(illuminant2)};
        const std::array<double, 3> n{neutral[0], neutral[1], neutral[2]};
        if (!(n[0] > 0 && n[1] > 0 && n[2] > 0)) return NLG_ERROR_INVALID;
        nlg::develop::Mat3 to_xyz;
        std::string error;
        if (!nlg::develop::camera_to_xyz(tags, n, to_xyz, *cct, error)) return NLG_ERROR_INVALID;
        return NLG_OK;
    });
}

nlg_result nlg_merge_dngs(const char* const* paths, int n, int ref, const char* out_path, nlg_merge_info* info,
                              char* message, int message_size) {
    return guarded(message, message_size, [&]() -> nlg_result {
        if (!paths || n <= 0 || !out_path) return NLG_ERROR_INVALID;
        std::vector<std::string> list;
        for (int i = 0; i < n; ++i) {
            if (!paths[i]) return NLG_ERROR_INVALID;
            list.emplace_back(paths[i]);
        }
        nlg::develop::MergeInfo mi;
        std::string error;
        const nlg::develop::ScopedLowPriority low;  // viewfinder and UI first (docs/38 §13)
        nlg::activity::DevelopScope developing;  // viewfinder diagnostics and quality control (docs/38 §13)
        nlg::activity::PhaseScope phase(nlg::activity::kMerge, "nlg.dev.merge");
        if (!nlg::develop::merge_dngs(list, ref, out_path, mi, error)) {
            copy_text(error, message, message_size);
            return NLG_ERROR_INVALID;
        }
        if (info) *info = nlg_merge_info{mi.width, mi.height, mi.frames, mi.n_eff, mi.mean_weight};
        return NLG_OK;
    });
}

nlg_result nlg_align_burst_dngs(const char* const* paths, int n, int ref, int* shifts, char* message,
                                int message_size) {
    return guarded(message, message_size, [&]() -> nlg_result {
        if (!paths || n <= 0) return NLG_ERROR_INVALID;
        std::vector<std::string> list;
        for (int i = 0; i < n; ++i) {
            if (!paths[i]) return NLG_ERROR_INVALID;
            list.emplace_back(paths[i]);
        }
        std::vector<std::pair<int, int>> sh;
        std::string error;
        const nlg::develop::ScopedLowPriority low;  // viewfinder and UI first (docs/38 §13)
        nlg::activity::DevelopScope developing;
        nlg::activity::PhaseScope phase(nlg::activity::kMerge, "nlg.dev.merge");
        if (!nlg::develop::align_burst_dngs(list, ref, sh, error)) {
            copy_text(error, message, message_size);
            return NLG_ERROR_INVALID;
        }
        if (shifts)
            for (int i = 0; i < n; ++i) {
                shifts[2 * i] = sh[size_t(i)].first;
                shifts[2 * i + 1] = sh[size_t(i)].second;
            }
        return NLG_OK;
    });
}

nlg_result nlg_merge_bracket_dngs(const char* const* paths, const double* exposures, int n, int ref, int blend_ref,
                                      const char* out_path, nlg_bracket_info* info, char* message, int message_size) {
    return guarded(message, message_size, [&]() -> nlg_result {
        if (!paths || !exposures || n <= 0 || !out_path) return NLG_ERROR_INVALID;
        std::vector<std::string> list;
        std::vector<double> exp;
        for (int i = 0; i < n; ++i) {
            if (!paths[i]) return NLG_ERROR_INVALID;
            list.emplace_back(paths[i]);
            exp.push_back(exposures[i]);
        }
        nlg::develop::BracketInfo bi;
        std::string error;
        const nlg::develop::ScopedLowPriority low;  // viewfinder and UI first (docs/38 §13)
        nlg::activity::DevelopScope developing;
        nlg::activity::PhaseScope phase(nlg::activity::kMerge, "nlg.dev.merge");
        if (!nlg::develop::merge_bracket_dngs(list, exp, ref, out_path, blend_ref != 0, bi, error)) {
            copy_text(error, message, message_size);
            return NLG_ERROR_INVALID;
        }
        if (info) *info = nlg_bracket_info{bi.width, bi.height, bi.frames, bi.n_eff, bi.scale, bi.baseline_ev, bi.min_ghost};
        return NLG_OK;
    });
}

size_t nlg_icc_profile(int color_space, uint8_t* dst, size_t capacity) {
    const std::vector<uint8_t> icc = nlg::develop::icc_profile(color_space == 1 ? nlg::develop::OutputSpace::DisplayP3
                                                                                  : nlg::develop::OutputSpace::Srgb);
    if (dst && capacity >= icc.size()) std::memcpy(dst, icc.data(), icc.size());
    return icc.size();
}

struct nlg_stack {
    nlg::develop::LongStack stack;
};

nlg_result nlg_stack_begin(const char* ref_dng, int trails, int align, nlg_stack** out, char* message,
                               int message_size) {
    return guarded(message, message_size, [&]() -> nlg_result {
        if (!ref_dng || !out) return NLG_ERROR_INVALID;
        auto st = std::make_unique<nlg_stack>();
        std::string error;
        if (!st->stack.begin(ref_dng, trails != 0, align != 0, error)) {
            copy_text(error, message, message_size);
            return NLG_ERROR_INVALID;
        }
        *out = st.release();
        return NLG_OK;
    });
}

nlg_result nlg_stack_add(nlg_stack* st, const uint16_t* raw, int width, int height, int row_stride,
                             const float black[4], float white, char* message, int message_size) {
    return guarded(message, message_size, [&]() -> nlg_result {
        if (!st || !raw || !black) return NLG_ERROR_INVALID;
        std::string error;
        if (!st->stack.add(raw, width, height, row_stride, black, white, error)) {
            copy_text(error, message, message_size);
            return NLG_ERROR_INVALID;
        }
        return NLG_OK;
    });
}

nlg_result nlg_stack_finish(nlg_stack* st, const char* out_path, nlg_stack_info* info, char* message,
                                int message_size) {
    return guarded(message, message_size, [&]() -> nlg_result {
        if (!st || !out_path) return NLG_ERROR_INVALID;
        nlg::develop::StackInfo si;
        std::string error;
        const bool ok = st->stack.finish(out_path, si, error);
        if (!ok) {
            copy_text(error, message, message_size);
            return NLG_ERROR_INVALID;
        }
        if (info) *info = nlg_stack_info{si.width, si.height, si.frames, si.mean_shift};
        return NLG_OK;
    });
}

void nlg_stack_destroy(nlg_stack* st) { delete st; }

nlg_result nlg_darkroom_add_exposures(nlg_darkroom* r, const char* const* paths, int n, char* message,
                                          int message_size) {
    return guarded(message, message_size, [&]() -> nlg_result {
        if (!r || (n > 0 && !paths)) return NLG_ERROR_INVALID;
        if (r->ctx.lost) return fail(r->ctx, "Vulkan device lost", message, message_size);
        std::vector<std::string> list;
        for (int i = 0; i < n; ++i) list.emplace_back(paths[i] ? paths[i] : "");
        std::string error;
        if (!r->session.add_exposures(list, nlg::develop::Meter::Center, error))
            return fail(r->ctx, error, message, message_size);
        return NLG_OK;
    });
}

nlg_result nlg_darkroom_set_module_inputs(nlg_darkroom* r, const char* module, const char* input, const float* v,
                                          int n) {
    if (!r || !module || !input || !v) return NLG_ERROR_INVALID;
    return guarded(nullptr, 0, [&]() -> nlg_result {
        return r->session.set_module_inputs(module, input, v, n) ? NLG_OK : NLG_ERROR_INVALID;
    });
}

}  // extern "C"

#if NLG_BOKEH
int nlg_bokeh_kernel(const char* lens_json, float signed_radius, float* rgb, int capacity) {
    if (!lens_json || !rgb) return 0;
    nlg::develop::BokehOptions o;
    std::string error;
    if (!nlg::develop::parse_bokeh_lens(lens_json, o, error)) return 0;
    int size = 0;
    std::vector<float> k[3];
    for (int c = 0; c < 3; ++c) k[c] = nlg::develop::bokeh_kernel(signed_radius, o, size, c);
    if (size <= 0 || size * size * 3 > capacity) return 0;
    float peak = 0.0f;
    for (const auto& kc : k)
        for (float v : kc) peak = std::max(peak, v);
    const float scale = peak > 0.0f ? 1.0f / peak : 0.0f;
    for (int i = 0; i < size * size; ++i)
        for (int c = 0; c < 3; ++c) rgb[i * 3 + c] = k[c][size_t(i)] * scale;
    return size;
}
#endif
