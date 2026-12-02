// Implementation of the C interface (include/nlg/nlg.h).
#include "nlg/nlg.h"

#include <cstdio>
#include <exception>
#include <new>
#include <string>

#include "core/api_util.h"
#include "vk/compute_smoke.h"
#include "vk/context.h"

#ifndef NLG_VERSION
#define NLG_VERSION "0.0.0"
#endif

struct nlg_engine {
    nlg::vk::Context vk;
};

namespace {
using nlg::api::copy_text;
}  // namespace

extern "C" {

void nlg_set_cache_dir(const char* dir) { nlg::vk::set_pipeline_cache_dir(dir ? dir : ""); }

nlg_result nlg_engine_create(nlg_engine** out, char* message, int message_size) {
    if (!out) return NLG_ERROR_INVALID;
    *out = nullptr;
    auto* engine = new (std::nothrow) nlg_engine();
    if (!engine) return NLG_ERROR_INVALID;
    try {  // exceptions (out of memory) must not run through JNI
        std::string error;
        if (!nlg::vk::create_context(engine->vk, error)) {
            copy_text(error, message, message_size);
            delete engine;
            return NLG_ERROR_VULKAN;
        }
        copy_text("ok", message, message_size);
    } catch (const std::exception&) {
        nlg::vk::destroy_context(engine->vk);
        delete engine;
        copy_text("internal error (out of memory?)", message, message_size);
        return NLG_ERROR_INVALID;
    }
    *out = engine;
    return NLG_OK;
}

void nlg_engine_destroy(nlg_engine* engine) {
    if (!engine) return;
    nlg::vk::destroy_context(engine->vk);
    delete engine;
}

nlg_result nlg_engine_get_info(const nlg_engine* engine, nlg_engine_info* info) {
    if (!engine || !info) return NLG_ERROR_INVALID;
    copy_text(NLG_VERSION, info->engine_version, sizeof(info->engine_version));
    copy_text(engine->vk.device_name, info->device_name, sizeof(info->device_name));
    copy_text(nlg::vk::version_string(engine->vk.api_version), info->vulkan_version, sizeof(info->vulkan_version));
    return NLG_OK;
}

nlg_result nlg_engine_selftest(nlg_engine* engine, char* message, int message_size) {
    if (!engine) return NLG_ERROR_INVALID;
    nlg::vk::SmokeResult r = nlg::vk::run_compute_smoke(engine->vk);
    copy_text(r.message, message, message_size);
    return r.ok ? NLG_OK : NLG_ERROR_SELFTEST;
}

}  // extern "C"
