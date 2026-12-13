// JNI bridge for app.nlg.core.engine (NlgEngine, Viewfinder).
#include <android/bitmap.h>
#include <android/hardware_buffer_jni.h>
#include <android/native_window_jni.h>
#include <jni.h>

#include <algorithm>
#include <cstdint>
#include <cstring>
#include <exception>
#include <memory>
#include <new>
#include <string>
#include <vector>

#include "../film/film_settings_fields.h"  // header only (nlg_engine does not have src/ in its search path)
#include "nlg/nlg.h"

namespace {
constexpr char kSep = '\x1f';  // field separator, split again in Kotlin

nlg_viewfinder* handle(jlong h) { return reinterpret_cast<nlg_viewfinder*>(h); }

// String from Java for the duration of a call (null stays nullptr)
struct Utf {
    JNIEnv* env;
    jstring s;
    const char* c;
    Utf(JNIEnv* e, jstring str) : env(e), s(str), c(str ? e->GetStringUTFChars(str, nullptr) : nullptr) {}
    Utf(const Utf&) = delete;
    Utf& operator=(const Utf&) = delete;
    ~Utf() {
        if (c) env->ReleaseStringUTFChars(s, c);
    }
};

// String[] from Java as copies (null entries as "") and their C pointers; local references are released per entry.
// False without memory: the exception must not run through JNI (std::terminate).
bool strings_of(JNIEnv* env, jobjectArray array, std::vector<std::string>& owned, std::vector<const char*>& ptrs) {
    try {
        const jsize n = env->GetArrayLength(array);
        for (jsize i = 0; i < n; ++i) {
            auto s = static_cast<jstring>(env->GetObjectArrayElement(array, i));
            {
                Utf u(env, s);  // release before DeleteLocalRef
                owned.emplace_back(u.c ? u.c : "");
            }
            env->DeleteLocalRef(s);
        }
        for (const auto& s : owned) ptrs.push_back(s.c_str());
        return true;
    } catch (const std::bad_alloc&) {
        return false;
    }
}

// Look from Kotlin (NativeLook in core:engine) as nlg_look: texts [pack, film, output, filter, aging, adjustments],
// numbers [scene light in K, exposure index, cross (≠ 0)]. The strings are valid as long as the object lives.
struct JniLook {
    JNIEnv* env;
    jobjectArray text;
    Utf pack, film, output, filters, aging, adjust;
    nlg_look look{};

    JniLook(JNIEnv* e, jobjectArray t, jdoubleArray values)
        : env(e), text(t), pack(e, at(0)), film(e, at(1)), output(e, at(2)), filters(e, at(3)), aging(e, at(4)),
          adjust(e, at(5)) {
        jdouble v[3] = {0.0, 0.0, 0.0};
        if (values) env->GetDoubleArrayRegion(values, 0, std::min<jsize>(3, env->GetArrayLength(values)), v);
        look = {pack.c, film.c, output.c, filters.c, aging.c, v[2] != 0.0 ? 1 : 0, v[0], v[1], adjust.c};
    }
    JniLook(const JniLook&) = delete;
    JniLook& operator=(const JniLook&) = delete;

private:
    jstring at(jsize i) const {
        return text && i < env->GetArrayLength(text) ? static_cast<jstring>(env->GetObjectArrayElement(text, i)) : nullptr;
    }
};

// Control values between Kotlin (FloatArray) and nlg_film_settings in the order of the field table
// (film/film_settings_fields.h); in Kotlin the strength is stored instead of neutral. The app checks on loading via
// nativeFilmSettingNames that its table is the same.
constexpr int kSettingCount = nlg::core::kFilmSettingCount;
static_assert(kSettingCount == NLG_FILM_SETTING_COUNT, "length of the JNI array does not match nlg_film_settings");

// Exactly kSettingCount values, otherwise false (the tables of app and engine do not fit together).
bool read_settings(JNIEnv* env, jfloatArray values, nlg_film_settings& s) {
    if (!values || env->GetArrayLength(values) != kSettingCount) return false;
    jfloat v[kSettingCount];
    env->GetFloatArrayRegion(values, 0, kSettingCount, v);
    nlg::core::unpack_settings(v, s);
    return true;
}

jfloatArray write_settings(JNIEnv* env, const nlg_film_settings& s) {
    jfloat v[kSettingCount];
    nlg::core::pack_settings(s, v);
    jfloatArray out = env->NewFloatArray(kSettingCount);
    if (!out) return nullptr;  // out of memory: OutOfMemoryError is pending
    env->SetFloatArrayRegion(out, 0, kSettingCount, v);
    return out;
}
}  // namespace

// Qualified names of the controls in the order of the float array (nlg_film_setting_name)
extern "C" JNIEXPORT jobjectArray JNICALL Java_app_nlg_core_engine_NlgEngine_nativeFilmSettingNames(JNIEnv* env, jobject) {
    const int n = nlg_film_setting_count();
    jclass string_class = env->FindClass("java/lang/String");
    if (!string_class) return nullptr;
    jobjectArray out = env->NewObjectArray(n, string_class, nullptr);
    env->DeleteLocalRef(string_class);
    if (!out) return nullptr;
    for (int i = 0; i < n; ++i) {
        jstring name = env->NewStringUTF(nlg_film_setting_name(i));
        env->SetObjectArrayElement(out, i, name);
        env->DeleteLocalRef(name);
    }
    return out;
}

namespace {
jstring self_test(JNIEnv* env) {
    char message[512] = {};
    nlg_engine* engine = nullptr;
    std::string ok = "0", version, device, vulkan, compute = "0", text;
    if (nlg_engine_create(&engine, message, sizeof(message)) == NLG_OK) {
        const std::unique_ptr<nlg_engine, void (*)(nlg_engine*)> owner(engine, nlg_engine_destroy);
        nlg_engine_info info{};
        nlg_engine_get_info(engine, &info);
        version = info.engine_version;
        device = info.device_name;
        vulkan = info.vulkan_version;
        const bool passed = nlg_engine_selftest(engine, message, sizeof(message)) == NLG_OK;
        compute = passed ? "1" : "0";
        ok = passed ? "1" : "0";
        text = message;
    } else {
        text = message;
    }
    const std::string out = ok + kSep + version + kSep + device + kSep + vulkan + kSep + compute + kSep + text;
    return env->NewStringUTF(out.c_str());
}
}  // namespace

extern "C" JNIEXPORT jstring JNICALL Java_app_nlg_core_engine_NlgEngine_nativeSelfTest(JNIEnv* env, jobject) {
    try {
        return self_test(env);
    } catch (const std::exception&) {
        return env->NewStringUTF("0");  // not passed, without details
    }
}

// --- Viewfinder -----------------------------------------------------------------------------------------

extern "C" JNIEXPORT jlong JNICALL Java_app_nlg_core_engine_Viewfinder_nativeCreate(JNIEnv* env, jclass, jobjectArray error) {
    char message[512] = {};
    nlg_viewfinder* v = nullptr;
    if (nlg_viewfinder_create(&v, message, sizeof(message)) != NLG_OK) {
        env->SetObjectArrayElement(error, 0, env->NewStringUTF(message));
        return 0;
    }
    return reinterpret_cast<jlong>(v);
}

extern "C" JNIEXPORT void JNICALL Java_app_nlg_core_engine_Viewfinder_nativeDestroy(JNIEnv*, jclass, jlong h) {
    nlg_viewfinder_destroy(handle(h));
}

extern "C" JNIEXPORT jstring JNICALL Java_app_nlg_core_engine_Viewfinder_nativeAttach(JNIEnv* env, jclass, jlong h, jobject surface) {
    ANativeWindow* window = ANativeWindow_fromSurface(env, surface);
    if (!window) return env->NewStringUTF("invalid surface");
    char message[512] = {};
    const nlg_result r = nlg_viewfinder_attach(handle(h), window, message, sizeof(message));
    ANativeWindow_release(window);  // the viewfinder holds its own reference
    return r == NLG_OK ? nullptr : env->NewStringUTF(message);
}

extern "C" JNIEXPORT void JNICALL Java_app_nlg_core_engine_Viewfinder_nativeDetach(JNIEnv*, jclass, jlong h) {
    nlg_viewfinder_detach(handle(h));
}

extern "C" JNIEXPORT void JNICALL Java_app_nlg_core_engine_Viewfinder_nativeSetOrientation(JNIEnv*, jclass, jlong h,
                                                                                           jint rotation, jboolean mirror) {
    nlg_viewfinder_set_orientation(handle(h), rotation, mirror ? 1 : 0);
}

extern "C" JNIEXPORT jstring JNICALL Java_app_nlg_core_engine_Viewfinder_nativeFrame(JNIEnv* env, jclass, jlong h,
                                                                                     jobject hardware_buffer, jlong timestamp) {
    AHardwareBuffer* buffer = AHardwareBuffer_fromHardwareBuffer(env, hardware_buffer);
    if (!buffer) return env->NewStringUTF("invalid HardwareBuffer");
    char message[512] = {};
    const nlg_result r = nlg_viewfinder_frame(handle(h), buffer, timestamp, message, sizeof(message));
    return r == NLG_OK ? nullptr : env->NewStringUTF(message);
}

extern "C" JNIEXPORT void JNICALL Java_app_nlg_core_engine_Viewfinder_nativeNoteCamera(JNIEnv*, jclass, jlong h,
                                                                                       jlong dropped, jlong requests) {
    nlg_viewfinder_note_camera(handle(h), uint64_t(dropped), uint64_t(requests));
}

extern "C" JNIEXPORT jdoubleArray JNICALL Java_app_nlg_core_engine_Viewfinder_nativeStats(JNIEnv* env, jclass, jlong h,
                                                                                          jobjectArray error) {
    nlg_viewfinder_stats s{};
    nlg_viewfinder_get_stats(handle(h), &s);
    const jdouble values[] = {double(s.frames), double(s.dropped), s.last_ms, s.mean_ms, s.fps,
                              double(s.buffer_width), double(s.buffer_height), double(s.surface_width),
                              double(s.surface_height), double(s.external_format), double(s.vk_format),
                              double(s.film_active), double(s.crossfade_frames), double(s.film_changes),
                              double(s.prebake_hits), double(s.prebake_misses), double(s.slow_frames),
                              double(s.late_frames), double(s.develop_active), double(s.develop_started),
                              s.p50_ms, s.p95_ms, s.gpu_meter_ms, s.gpu_pre_ms, s.gpu_film_ms};
    env->SetObjectArrayElement(error, 0, env->NewStringUTF(s.last_error));
    jdoubleArray out = env->NewDoubleArray(sizeof(values) / sizeof(values[0]));
    if (!out) return nullptr;
    env->SetDoubleArrayRegion(out, 0, sizeof(values) / sizeof(values[0]), values);
    return out;
}

extern "C" JNIEXPORT void JNICALL Java_app_nlg_core_engine_Viewfinder_nativeClearFilm(JNIEnv*, jclass, jlong h) {
    nlg_viewfinder_clear_film(handle(h));
}

extern "C" JNIEXPORT jstring JNICALL Java_app_nlg_core_engine_Viewfinder_nativeSetFilmPack(
    JNIEnv* env, jclass, jlong h, jobjectArray look_text, jdoubleArray look_values) {
    char message[512] = {};
    const JniLook l(env, look_text, look_values);
    const nlg_result r = nlg_viewfinder_set_film_pack(handle(h), &l.look, message, sizeof(message));
    return r == NLG_OK ? nullptr : env->NewStringUTF(message);
}

// Prebaking for the preset carousel (docs/17 §4.3); ready = 1 if the tables are already available.
extern "C" JNIEXPORT jstring JNICALL Java_app_nlg_core_engine_Viewfinder_nativePrebakeFilmPack(
    JNIEnv* env, jclass, jlong h, jobjectArray look_text, jdoubleArray look_values) {
    char message[512] = {};
    const JniLook l(env, look_text, look_values);
    const nlg_result r = nlg_viewfinder_prebake_film_pack(handle(h), &l.look, message, sizeof(message));
    return r == NLG_OK ? nullptr : env->NewStringUTF(message);
}

extern "C" JNIEXPORT jboolean JNICALL Java_app_nlg_core_engine_Viewfinder_nativeFilmPackReady(
    JNIEnv* env, jclass, jlong h, jobjectArray look_text, jdoubleArray look_values) {
    const JniLook l(env, look_text, look_values);
    return nlg_viewfinder_film_pack_ready(handle(h), &l.look) != 0;
}

extern "C" JNIEXPORT void JNICALL Java_app_nlg_core_engine_Viewfinder_nativeClearPrebaked(JNIEnv*, jclass, jlong h) {
    nlg_viewfinder_clear_prebaked(handle(h));
}

extern "C" JNIEXPORT void JNICALL Java_app_nlg_core_engine_Viewfinder_nativeSetFilmSettings(JNIEnv* env, jclass, jlong h,
                                                                                             jfloatArray values) {
    nlg_film_settings s{};
    if (!read_settings(env, values, s)) return;
    nlg_viewfinder_set_film_settings(handle(h), &s);
}

extern "C" JNIEXPORT void JNICALL Java_app_nlg_core_engine_Viewfinder_nativeSetHqPreview(JNIEnv*, jclass, jlong h,
                                                                                          jboolean on) {
    nlg_viewfinder_set_hq_preview(handle(h), on ? 1 : 0);
}

extern "C" JNIEXPORT void JNICALL Java_app_nlg_core_engine_Viewfinder_nativeSetFrameAspect(JNIEnv*, jclass, jlong h,
                                                                                            jdouble aspect) {
    nlg_viewfinder_set_frame_aspect(handle(h), aspect);
}

extern "C" JNIEXPORT jfloatArray JNICALL Java_app_nlg_core_engine_Viewfinder_nativeFilmSettings(JNIEnv* env, jclass, jlong h) {
    nlg_film_settings s{};
    nlg_viewfinder_get_film_settings(handle(h), &s);
    return write_settings(env, s);
}

extern "C" JNIEXPORT void JNICALL Java_app_nlg_core_engine_Viewfinder_nativeCaptureExposure(JNIEnv*, jclass, jlong h) {
    nlg_viewfinder_capture_exposure(handle(h));
}

extern "C" JNIEXPORT void JNICALL Java_app_nlg_core_engine_Viewfinder_nativeClearExposures(JNIEnv*, jclass, jlong h) {
    nlg_viewfinder_clear_exposures(handle(h));
}

extern "C" JNIEXPORT jint JNICALL Java_app_nlg_core_engine_Viewfinder_nativeExposureCount(JNIEnv*, jclass, jlong h) {
    return nlg_viewfinder_exposure_count(handle(h));
}

extern "C" JNIEXPORT jdouble JNICALL Java_app_nlg_core_engine_Viewfinder_nativeMeter(JNIEnv*, jclass, jlong h) {
    return nlg_viewfinder_meter(handle(h));
}

extern "C" JNIEXPORT jdouble JNICALL Java_app_nlg_core_engine_Viewfinder_nativeLiftNeed(JNIEnv*, jclass, jlong h) {
    return nlg_viewfinder_lift_need(handle(h));
}

extern "C" JNIEXPORT void JNICALL Java_app_nlg_core_engine_Viewfinder_nativeSetFrameExposure(JNIEnv*, jclass, jlong h,
                                                                                            jlong ts, jdouble exposure,
                                                                                            jdouble comp_ev) {
    nlg_viewfinder_set_frame_exposure(handle(h), ts, exposure, comp_ev);
}

// Missing or too short matrices (cm2, cc1, cc2) are passed on as nullptr, cm1 and neutral are required.
extern "C" JNIEXPORT void JNICALL Java_app_nlg_core_engine_Viewfinder_nativeCalibRaw(
    JNIEnv* env, jclass, jlong h, jlong ts, jfloatArray rgb, jint w, jint gh, jdoubleArray cm1, jdoubleArray cm2,
    jdoubleArray cc1, jdoubleArray cc2, jint ill1, jint ill2, jdoubleArray neutral) {
    if (!rgb || !cm1 || !neutral || w <= 0 || gh <= 0 || env->GetArrayLength(neutral) < 3) return;
    const int64_t count = int64_t(w) * int64_t(gh) * 3;
    if (int64_t(env->GetArrayLength(rgb)) < count) return;
    auto doubles = [&](jdoubleArray a, double* out) {
        if (!a || env->GetArrayLength(a) < 9) return false;
        env->GetDoubleArrayRegion(a, 0, 9, out);
        return true;
    };
    double m1[9], m2[9], c1[9], c2[9], n[3];
    if (!doubles(cm1, m1)) return;
    const bool has_m2 = doubles(cm2, m2), has_c1 = doubles(cc1, c1), has_c2 = doubles(cc2, c2);
    env->GetDoubleArrayRegion(neutral, 0, 3, n);
    std::vector<float> g;
    try {
        g.resize(size_t(count));
    } catch (const std::bad_alloc&) {
        return;  // without memory only this measurement is dropped
    }
    env->GetFloatArrayRegion(rgb, 0, jsize(g.size()), g.data());
    nlg_viewfinder_calib_raw(handle(h), ts, g.data(), w, gh, m1, has_m2 ? m2 : nullptr, has_c1 ? c1 : nullptr,
                             has_c2 ? c2 : nullptr, ill1, ill2, n);
}

extern "C" JNIEXPORT void JNICALL Java_app_nlg_core_engine_Viewfinder_nativeCalibReset(JNIEnv*, jclass, jlong h) {
    nlg_viewfinder_calib_reset(handle(h));
}

extern "C" JNIEXPORT void JNICALL Java_app_nlg_core_engine_Viewfinder_nativeSetDetectRate(JNIEnv*, jclass, jlong h,
                                                                                         jdouble hz) {
    nlg_viewfinder_set_detect_rate(handle(h), hz);
}

// Image for detection into a direct buffer: width << 16 | height, 0 = no new one
extern "C" JNIEXPORT jint JNICALL Java_app_nlg_core_engine_Viewfinder_nativeTakeDetectFrame(JNIEnv* env, jclass,
                                                                                           jlong h, jobject buffer) {
    auto* data = static_cast<uint8_t*>(env->GetDirectBufferAddress(buffer));
    const jlong capacity = env->GetDirectBufferCapacity(buffer);
    if (!data || capacity <= 0) return 0;
    int w = 0, hh = 0;
    if (!nlg_viewfinder_take_detect_frame(handle(h), data, int(capacity), &w, &hh)) return 0;
    return jint((w << 16) | hh);
}

// Depth of the scene for the modules (w × h values, camera buffer, 1 = near); null = none
extern "C" JNIEXPORT void JNICALL Java_app_nlg_core_engine_Viewfinder_nativeSetSceneDepth(JNIEnv* env, jclass, jlong h,
                                                                                         jfloatArray depth, jint w,
                                                                                         jint hh) {
    std::vector<float> d;
    const int64_t n = w > 0 && hh > 0 ? int64_t(w) * hh : 0;
    if (depth && n > 0 && n <= (int64_t(1) << 24) && env->GetArrayLength(depth) >= n) {
        try {
            d.resize(size_t(n));
        } catch (const std::bad_alloc&) {
            d.clear();  // without memory no depth
        }
        if (!d.empty()) env->GetFloatArrayRegion(depth, 0, jsize(n), d.data());
    }
    nlg_viewfinder_set_scene_depth(handle(h), d.empty() ? nullptr : d.data(), d.empty() ? 0 : w, d.empty() ? 0 : hh);
}

#if NLG_BOKEH
// Bokeh in the viewfinder (docs/35 K6): lens exactly NLG_VIEWFINDER_BOKEH_VALUES values in the order of
// nlg_viewfinder_set_bokeh (shorter = bokeh off), depth w × h or null (then the image stays sharp)
extern "C" JNIEXPORT void JNICALL Java_app_nlg_core_engine_Viewfinder_nativeSetBokeh(JNIEnv* env, jclass, jlong h, jboolean on,
                                                                                    jfloatArray lens, jfloatArray depth,
                                                                                    jint w, jint hh, jfloat fu, jfloat fv) {
    if (!on || !lens || env->GetArrayLength(lens) < NLG_VIEWFINDER_BOKEH_VALUES) {
        nlg_viewfinder_set_bokeh(handle(h), 0, nullptr, nullptr, 0, 0, 0.5f, 0.5f);
        return;
    }
    float l[NLG_VIEWFINDER_BOKEH_VALUES];
    env->GetFloatArrayRegion(lens, 0, NLG_VIEWFINDER_BOKEH_VALUES, l);
    std::vector<float> d;
    // w · hh in 64 bit (int overflowed past the length check) and bounded to 16 M values
    const int64_t n = w > 0 && hh > 0 ? int64_t(w) * hh : 0;
    if (depth && n > 0 && n <= (int64_t(1) << 24) && env->GetArrayLength(depth) >= n) {
        try {
            d.resize(size_t(n));
        } catch (const std::bad_alloc&) {
            d.clear();  // without memory the image stays sharp
        }
        if (!d.empty()) env->GetFloatArrayRegion(depth, 0, jsize(n), d.data());
    }
    nlg_viewfinder_set_bokeh(handle(h), 1, l, d.empty() ? nullptr : d.data(), d.empty() ? 0 : w, d.empty() ? 0 : hh, fu, fv);
}
#endif

namespace {
// Named input of a module from Java to set (nlg_viewfinder_set_module_inputs or nlg_darkroom_set_module_inputs);
// false if an argument is missing or if set rejects (unknown module, unknown input, wrong number)
template <typename Set>
bool module_inputs_from_java(JNIEnv* env, jstring module, jstring input, jfloatArray values, Set set) {
    if (!module || !input || !values) return false;
    const Utf m(env, module), in(env, input);
    const jsize n = env->GetArrayLength(values);
    std::vector<float> v;
    try {
        v.resize(static_cast<size_t>(n));
    } catch (const std::bad_alloc&) {
        return false;  // an exception must not leave a JNI function (std::terminate)
    }
    if (n > 0) env->GetFloatArrayRegion(values, 0, n, v.data());
    return m.c && in.c && set(m.c, in.c, v.data(), int(n)) == NLG_OK;
}
}  // namespace

extern "C" JNIEXPORT jboolean JNICALL Java_app_nlg_core_engine_Viewfinder_nativeSetModuleInputs(
    JNIEnv* env, jclass, jlong h, jstring module, jstring input, jfloatArray values) {
    auto set = [&](const char* m, const char* in, const float* v, int n) {
        return nlg_viewfinder_set_module_inputs(handle(h), m, in, v, n);
    };
    return module_inputs_from_java(env, module, input, values, set);
}

// --- Development (M3) -------------------------------------------------------------------------------

namespace {
nlg_developer* dev_handle(jlong h) { return reinterpret_cast<nlg_developer*>(h); }

}  // namespace

extern "C" JNIEXPORT jlong JNICALL Java_app_nlg_core_engine_Developer_nativeCreate(JNIEnv* env, jclass, jobjectArray error) {
    char message[512] = {};
    nlg_developer* d = nullptr;
    if (nlg_developer_create(&d, message, sizeof(message)) != NLG_OK) {
        env->SetObjectArrayElement(error, 0, env->NewStringUTF(message));
        return 0;
    }
    return reinterpret_cast<jlong>(d);
}

extern "C" JNIEXPORT void JNICALL Java_app_nlg_core_engine_Developer_nativeDestroy(JNIEnv*, jclass, jlong h) {
    nlg_developer_destroy(dev_handle(h));
}

extern "C" JNIEXPORT jstring JNICALL Java_app_nlg_core_engine_Developer_nativeWarmUp(JNIEnv* env, jclass, jlong h,
                                                                                    jstring pack, jstring film,
                                                                                    jstring output) {
    Utf p(env, pack), f(env, film), o(env, output);
    char message[512] = {};
    if (nlg_developer_warm_up(dev_handle(h), p.c, f.c, o.c, message, sizeof(message)) == NLG_OK) return nullptr;
    return env->NewStringUTF(message);
}

// Result: [width, height, orientation, CCT, blown out, raw ms, bake ms, film ms]; status or error in text[0]
extern "C" JNIEXPORT jdoubleArray JNICALL Java_app_nlg_core_engine_Developer_nativeDevelop(
    JNIEnv* env, jclass, jlong h, jstring dng, jobjectArray look_text, jdoubleArray look_values, jint meter,
    jfloatArray settings, jdoubleArray file_out, jbyteArray exif, jobjectArray text) {
    Utf d(env, dng);
    const JniLook l(env, look_text, look_values);
    nlg_film_settings s{};
    const bool has_settings = read_settings(env, settings, s);
    nlg_develop_request req{d.c, l.look, meter, has_settings ? &s : nullptr};
    // Output: [format, color space, aspect ratio, film format in mm, megapixels, quality, 4:2:0]
    if (file_out && env->GetArrayLength(file_out) >= 7) {
        jdouble v[7];
        env->GetDoubleArrayRegion(file_out, 0, 7, v);
        req.output_format = int(v[0]);
        req.color_space = int(v[1]);
        req.aspect = v[2];
        req.format_long_mm = v[3];
        req.megapixels = v[4];
        req.quality = int(v[5]);
        req.subsampling420 = v[6] != 0.0 ? 1 : 0;
        if (env->GetArrayLength(file_out) >= 8) {  // [7] zoom (crop, docs/14 §4.4)
            jdouble z = 1.0;
            env->GetDoubleArrayRegion(file_out, 7, 1, &z);
            req.zoom = z;
        }
        if (env->GetArrayLength(file_out) >= 10) {  // [8], [9] reference frame of the photo size (docs/21)
            jdouble fr[2] = {0, 0};
            env->GetDoubleArrayRegion(file_out, 8, 2, fr);
            req.frame_long = int(fr[0]);
            req.frame_short = int(fr[1]);
        }
        if (env->GetArrayLength(file_out) >= 14)  // [10 … 13] face as metering region in the raw (docs/22)
            env->GetDoubleArrayRegion(file_out, 10, 4, req.meter_region);
        if (env->GetArrayLength(file_out) >= 15)  // [14] viewfinder meter value (docs/22 §4)
            env->GetDoubleArrayRegion(file_out, 14, 1, &req.view_meter);
        if (env->GetArrayLength(file_out) >= 16) {  // [15] limit of the meter value (docs/22 §4.1)
            jdouble lim = 0.0;
            env->GetDoubleArrayRegion(file_out, 15, 1, &lim);
            req.view_limit = lim != 0.0 ? 1 : 0;
        }
    }
    std::vector<uint8_t> exif_bytes;
    if (exif) {
        try {
            exif_bytes.resize(size_t(env->GetArrayLength(exif)));
        } catch (const std::bad_alloc&) {
            env->SetObjectArrayElement(text, 0, env->NewStringUTF("not enough memory"));
            return nullptr;
        }
        env->GetByteArrayRegion(exif, 0, jsize(exif_bytes.size()), reinterpret_cast<jbyte*>(exif_bytes.data()));
        req.exif = exif_bytes.data();
        req.exif_size = exif_bytes.size();
    }
    nlg_develop_info info{};
    char message[512] = {};
    if (nlg_develop(dev_handle(h), &req, &info, message, sizeof(message)) != NLG_OK) {
        env->SetObjectArrayElement(text, 0, env->NewStringUTF(message));
        return nullptr;
    }
    env->SetObjectArrayElement(text, 0, env->NewStringUTF(info.status));
    const jdouble values[9] = {double(info.width), double(info.height), double(info.orientation), info.cct_k,
                               info.clipped_share, info.raw_ms, info.bake_ms, info.render_ms, double(info.encoded_size)};
    jdoubleArray out = env->NewDoubleArray(9);
    if (!out) return nullptr;
    env->SetDoubleArrayRegion(out, 0, 9, values);
    return out;
}

extern "C" JNIEXPORT jboolean JNICALL Java_app_nlg_core_engine_Developer_nativeCopyEncoded(JNIEnv* env, jclass, jlong h,
                                                                                          jbyteArray dst) {
    const uint8_t* data = nullptr;
    size_t size = 0;
    if (nlg_developer_encoded(dev_handle(h), &data, &size) != NLG_OK || size > size_t(env->GetArrayLength(dst)))
        return JNI_FALSE;
    env->SetByteArrayRegion(dst, 0, jsize(size), reinterpret_cast<const jbyte*>(data));
    nlg_developer_release_encoded(dev_handle(h));
    return JNI_TRUE;
}

// As nativeCopyEncoded, into a direct buffer (outside the Java heap)
extern "C" JNIEXPORT jboolean JNICALL Java_app_nlg_core_engine_Developer_nativeCopyEncodedDirect(JNIEnv* env, jclass,
                                                                                                jlong h, jobject buffer) {
    auto* dst = static_cast<uint8_t*>(env->GetDirectBufferAddress(buffer));
    const jlong cap = env->GetDirectBufferCapacity(buffer);
    const uint8_t* data = nullptr;
    size_t size = 0;
    if (!dst || cap < 0 || nlg_developer_encoded(dev_handle(h), &data, &size) != NLG_OK || size > size_t(cap))
        return JNI_FALSE;
    std::memcpy(dst, data, size);
    nlg_developer_release_encoded(dev_handle(h));
    return JNI_TRUE;
}

// RGBA8 output straight into the pixels of an ARGB_8888 bitmap (KT-08): no direct buffer on the Java heap in between
extern "C" JNIEXPORT jboolean JNICALL Java_app_nlg_core_engine_Developer_nativeCopyEncodedBitmap(JNIEnv* env, jclass,
                                                                                                jlong h, jobject bitmap) {
    AndroidBitmapInfo info{};
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        info.format != ANDROID_BITMAP_FORMAT_RGBA_8888)
        return JNI_FALSE;
    const size_t row = size_t(info.width) * 4;
    const uint8_t* data = nullptr;
    size_t size = 0;
    if (info.stride < row || nlg_developer_encoded(dev_handle(h), &data, &size) != NLG_OK || size < row * info.height)
        return JNI_FALSE;
    void* pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;
    if (!pixels) {
        AndroidBitmap_unlockPixels(env, bitmap);
        return JNI_FALSE;
    }
    auto* dst = static_cast<uint8_t*>(pixels);
    if (info.stride == row) {
        std::memcpy(dst, data, row * info.height);
    } else {
        for (uint32_t y = 0; y < info.height; ++y) std::memcpy(dst + size_t(y) * info.stride, data + y * row, row);
    }
    const bool unlocked = AndroidBitmap_unlockPixels(env, bitmap) == ANDROID_BITMAP_RESULT_SUCCESS;
    nlg_developer_release_encoded(dev_handle(h));
    return unlocked ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL Java_app_nlg_core_engine_Developer_nativeCopyRgba(JNIEnv* env, jclass, jlong h,
                                                                                       jobject buffer) {
    auto* dst = static_cast<uint8_t*>(env->GetDirectBufferAddress(buffer));
    const jlong cap = env->GetDirectBufferCapacity(buffer);
    if (!dst || cap <= 0) return JNI_FALSE;
    return nlg_developer_copy_rgba(dev_handle(h), dst, size_t(cap)) == NLG_OK ? JNI_TRUE : JNI_FALSE;
}

// --- Development space (M5) --------------------------------------------------------------------------

namespace {
nlg_darkroom* room(jlong h) { return reinterpret_cast<nlg_darkroom*>(h); }
}  // namespace

extern "C" JNIEXPORT jlong JNICALL Java_app_nlg_core_engine_DarkroomSession_nativeOpen(
    JNIEnv* env, jclass, jlong dev, jstring dng, jint max_size, jint meter, jdouble view_meter, jboolean view_limit,
    jdouble zoom, jdouble aspect, jdouble format_long_mm, jobjectArray error) {
    Utf d(env, dng);
    char message[512] = {};
    nlg_darkroom* r = nullptr;
    if (nlg_darkroom_open(dev_handle(dev), d.c, max_size, meter, view_meter, view_limit ? 1 : 0, zoom, aspect, format_long_mm, &r,
                          message, sizeof(message)) != NLG_OK) {
        env->SetObjectArrayElement(error, 0, env->NewStringUTF(message));
        return 0;
    }
    return reinterpret_cast<jlong>(r);
}

extern "C" JNIEXPORT void JNICALL Java_app_nlg_core_engine_DarkroomSession_nativeClose(JNIEnv*, jclass, jlong h) {
    nlg_darkroom_close(room(h));
}

extern "C" JNIEXPORT jboolean JNICALL Java_app_nlg_core_engine_DarkroomSession_nativeSetFormat(JNIEnv*, jclass, jlong h,
                                                                                               jdouble aspect,
                                                                                               jdouble format_long_mm) {
    return nlg_darkroom_set_format(room(h), aspect, format_long_mm) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jstring JNICALL Java_app_nlg_core_engine_DarkroomSession_nativeSetLook(
    JNIEnv* env, jclass, jlong h, jobjectArray look_text, jdoubleArray look_values) {
    const JniLook l(env, look_text, look_values);
    char message[512] = {};
    const nlg_result r = nlg_darkroom_set_look(room(h), &l.look, message, sizeof(message));
    return r == NLG_OK ? nullptr : env->NewStringUTF(message);
}

// [width, height, orientation, measured CCT, CCT of the look, width and height without crop]; status in text[0]
extern "C" JNIEXPORT jdoubleArray JNICALL Java_app_nlg_core_engine_DarkroomSession_nativeInfo(JNIEnv* env, jclass, jlong h,
                                                                                              jobjectArray text) {
    nlg_darkroom_info info{};
    if (nlg_darkroom_get_info(room(h), &info) != NLG_OK) return nullptr;
    env->SetObjectArrayElement(text, 0, env->NewStringUTF(info.status));
    const jdouble v[7] = {double(info.width), double(info.height), double(info.orientation), info.measured_cct_k,
                          info.look_cct_k, double(info.scene_width), double(info.scene_height)};
    jdoubleArray out = env->NewDoubleArray(7);
    if (!out) return nullptr;
    env->SetDoubleArrayRegion(out, 0, 7, v);
    return out;
}

extern "C" JNIEXPORT jfloatArray JNICALL Java_app_nlg_core_engine_DarkroomSession_nativeDefaults(JNIEnv* env, jclass, jlong h) {
    nlg_film_settings s{};
    nlg_darkroom_get_defaults(room(h), &s);
    return write_settings(env, s);
}

extern "C" JNIEXPORT jstring JNICALL Java_app_nlg_core_engine_DarkroomSession_nativeRender(
    JNIEnv* env, jclass, jlong h, jfloatArray settings, jobject buffer) {
    nlg_film_settings s{};
    const bool has = read_settings(env, settings, s);
    auto* dst = static_cast<uint8_t*>(env->GetDirectBufferAddress(buffer));
    const jlong cap = env->GetDirectBufferCapacity(buffer);
    if (!dst || cap <= 0) return env->NewStringUTF("buffer not direct");
    char message[512] = {};
    const nlg_result r = nlg_darkroom_render(room(h), has ? &s : nullptr, dst, size_t(cap), message, sizeof(message));
    return r == NLG_OK ? nullptr : env->NewStringUTF(message);
}

// --- Zoom in the development space: region at full resolution ----------------------------------------------------
extern "C" JNIEXPORT jstring JNICALL Java_app_nlg_core_engine_DarkroomSession_nativeOpenDetail(
    JNIEnv* env, jclass, jlong h, jint rw, jint rh, jintArray size) {
    char message[512] = {};
    int v[4] = {0, 0, 0, 0};
    if (nlg_darkroom_open_detail(room(h), rw, rh, v, message, sizeof(message)) != NLG_OK) return env->NewStringUTF(message);
    const jint out[4] = {v[0], v[1], v[2], v[3]};
    env->SetIntArrayRegion(size, 0, 4, out);
    return nullptr;
}

extern "C" JNIEXPORT jstring JNICALL Java_app_nlg_core_engine_DarkroomSession_nativeRenderDetail(
    JNIEnv* env, jclass, jlong h, jfloatArray settings, jint x, jint y, jobject buffer, jintArray origin) {
    nlg_film_settings s{};
    const bool has = read_settings(env, settings, s);
    auto* dst = static_cast<uint8_t*>(env->GetDirectBufferAddress(buffer));
    const jlong cap = env->GetDirectBufferCapacity(buffer);
    if (!dst || cap <= 0) return env->NewStringUTF("buffer not direct");
    char message[512] = {};
    int o[2] = {0, 0};
    const nlg_result r = nlg_darkroom_render_detail(room(h), has ? &s : nullptr, x, y, dst, size_t(cap), o, message,
                                                    sizeof(message));
    if (r != NLG_OK) return env->NewStringUTF(message);
    const jint ov[2] = {o[0], o[1]};
    env->SetIntArrayRegion(origin, 0, 2, ov);
    return nullptr;
}

#if NLG_BOKEH
// --- Core image of a lens (docs/42 §6.5): size × size × 3 values (0 … 1) or null ------------------------------
extern "C" JNIEXPORT jfloatArray JNICALL Java_app_nlg_core_engine_NlgEngine_nativeBokehKernel(JNIEnv* env, jobject,
                                                                                            jstring lens, jfloat radius) {
    std::vector<float> rgb;
    try {
        rgb.resize(size_t(64) * 64 * 3);  // radius up to about 30 px
    } catch (const std::bad_alloc&) {
        return nullptr;
    }
    const int size = [&] {
        Utf json(env, lens);
        return nlg_bokeh_kernel(json.c, radius, rgb.data(), int(rgb.size()));
    }();
    if (size <= 0) return nullptr;
    jfloatArray out = env->NewFloatArray(size * size * 3);
    if (!out) return nullptr;
    env->SetFloatArrayRegion(out, 0, size * size * 3, rgb.data());
    return out;
}
#endif

// --- Scene light (docs/12 §9): color temperature from the camera's white balance ---------------------------------
// matrices: 36 values (cm1, cm2, cc1, cc2), NaN at the start of a matrix = missing; returns 0 on error.
extern "C" JNIEXPORT jdouble JNICALL Java_app_nlg_core_engine_NlgEngine_nativeSceneCct(
    JNIEnv* env, jobject, jdoubleArray matrices, jint ill1, jint ill2, jdoubleArray neutral) {
    if (env->GetArrayLength(matrices) < 36 || env->GetArrayLength(neutral) < 3) return 0.0;
    jdouble m[36], n[3];
    env->GetDoubleArrayRegion(matrices, 0, 36, m);
    env->GetDoubleArrayRegion(neutral, 0, 3, n);
    auto mat = [&](int k) -> const double* { return m[9 * k] == m[9 * k] ? &m[9 * k] : nullptr; };  // NaN ≠ NaN
    double cct = 0.0;
    return nlg_scene_cct(mat(0), mat(1), mat(2), mat(3), ill1, ill2, n, &cct) == NLG_OK ? cct : 0.0;
}

// --- Burst merge (docs/04 §3): [width, height, frames, N_eff, mean weight]; error in error[0] -------------
extern "C" JNIEXPORT jdoubleArray JNICALL Java_app_nlg_core_engine_Developer_nativeMerge(
    JNIEnv* env, jclass, jobjectArray paths, jint ref, jstring out, jobjectArray error) {
    const jsize n = env->GetArrayLength(paths);
    std::vector<std::string> owned;
    std::vector<const char*> ptrs;
    if (!strings_of(env, paths, owned, ptrs)) {
        env->SetObjectArrayElement(error, 0, env->NewStringUTF("not enough memory"));
        return nullptr;
    }
    Utf o(env, out);
    nlg_merge_info info{};
    char message[512] = {};
    if (nlg_merge_dngs(ptrs.data(), int(n), ref, o.c, &info, message, sizeof(message)) != NLG_OK) {
        env->SetObjectArrayElement(error, 0, env->NewStringUTF(message));
        return nullptr;
    }
    const jdouble v[5] = {double(info.width), double(info.height), double(info.frames), info.n_eff, info.mean_weight};
    jdoubleArray arr = env->NewDoubleArray(5);
    if (!arr) return nullptr;
    env->SetDoubleArrayRegion(arr, 0, 5, v);
    return arr;
}

// --- Burst alignment (docs/50 C1): shifts per frame [dy0, dx0, dy1, dx1, …] in raw pixels; error in error[0] ------
extern "C" JNIEXPORT jintArray JNICALL Java_app_nlg_core_engine_Developer_nativeAlignBurst(
    JNIEnv* env, jclass, jobjectArray paths, jint ref, jobjectArray error) {
    const jsize n = env->GetArrayLength(paths);
    std::vector<std::string> owned;
    std::vector<const char*> ptrs;
    if (!strings_of(env, paths, owned, ptrs)) {
        env->SetObjectArrayElement(error, 0, env->NewStringUTF("not enough memory"));
        return nullptr;
    }
    std::vector<jint> shifts(size_t(n) * 2);
    char message[512] = {};
    if (nlg_align_burst_dngs(ptrs.data(), int(n), ref, reinterpret_cast<int*>(shifts.data()), message,
                             sizeof(message)) != NLG_OK) {
        env->SetObjectArrayElement(error, 0, env->NewStringUTF(message));
        return nullptr;
    }
    jintArray arr = env->NewIntArray(jsize(shifts.size()));
    if (!arr) return nullptr;
    env->SetIntArrayRegion(arr, 0, jsize(shifts.size()), shifts.data());
    return arr;
}

// --- HDR merge (docs/16): [width, height, frames, N_eff, scale, BaselineExposure, smallest ghost factor] ------
extern "C" JNIEXPORT jdoubleArray JNICALL Java_app_nlg_core_engine_Developer_nativeMergeBracket(
    JNIEnv* env, jclass, jobjectArray paths, jdoubleArray exposures, jint ref, jboolean blend_ref, jstring out,
    jobjectArray error) {
    const jsize n = env->GetArrayLength(paths);
    if (env->GetArrayLength(exposures) != n) {
        env->SetObjectArrayElement(error, 0, env->NewStringUTF("exposures do not match the frames"));
        return nullptr;
    }
    std::vector<std::string> owned;
    std::vector<const char*> ptrs;
    std::vector<double> exp;
    bool listed = strings_of(env, paths, owned, ptrs);
    try {
        exp.resize(static_cast<size_t>(n));
    } catch (const std::bad_alloc&) {
        listed = false;
    }
    if (!listed) {
        env->SetObjectArrayElement(error, 0, env->NewStringUTF("not enough memory"));
        return nullptr;
    }
    env->GetDoubleArrayRegion(exposures, 0, n, exp.data());
    Utf o(env, out);
    nlg_bracket_info info{};
    char message[512] = {};
    if (nlg_merge_bracket_dngs(ptrs.data(), exp.data(), int(n), ref, blend_ref ? 1 : 0, o.c, &info, message,
                                 sizeof(message)) != NLG_OK) {
        env->SetObjectArrayElement(error, 0, env->NewStringUTF(message));
        return nullptr;
    }
    const jdouble v[7] = {double(info.width), double(info.height), double(info.frames), info.n_eff, info.scale,
                          info.baseline_ev, info.min_ghost};
    jdoubleArray arr = env->NewDoubleArray(7);
    if (!arr) return nullptr;
    env->SetDoubleArrayRegion(arr, 0, 7, v);
    return arr;
}

extern "C" JNIEXPORT void JNICALL Java_app_nlg_core_engine_NlgEngine_nativeSetCacheDir(JNIEnv* env, jobject, jstring dir) {
    Utf d(env, dir);
    nlg_set_cache_dir(d.c);
}

// --- Crash reports (M6) -------------------------------------------------------------------------------------
extern "C" JNIEXPORT void JNICALL Java_app_nlg_core_engine_NlgEngine_nativeCrashReports(JNIEnv* env, jobject, jstring dir) {
    Utf d(env, dir);
    nlg_crash_reports(d.c);
}

extern "C" JNIEXPORT jboolean JNICALL Java_app_nlg_core_engine_NlgEngine_nativeCrashTestWrite(JNIEnv*, jobject) {
    return nlg_crash_reports_test_write() ? JNI_TRUE : JNI_FALSE;
}

// --- ICC profile of the output space (WebP, docs/09 §3.1) -------------------------------------------------
extern "C" JNIEXPORT jbyteArray JNICALL Java_app_nlg_core_engine_Developer_nativeIccProfile(JNIEnv* env, jclass,
                                                                                            jboolean display_p3) {
    const int space = display_p3 ? 1 : 0;
    std::vector<uint8_t> icc;
    try {
        icc.resize(nlg_icc_profile(space, nullptr, 0));
    } catch (const std::bad_alloc&) {
        jclass oom = env->FindClass("java/lang/OutOfMemoryError");  // same error as NewByteArray when out of memory
        if (oom) env->ThrowNew(oom, "ICC profile");
        return nullptr;
    }
    nlg_icc_profile(space, icc.data(), icc.size());
    jbyteArray out = env->NewByteArray(jsize(icc.size()));
    if (!out) return nullptr;
    env->SetByteArrayRegion(out, 0, jsize(icc.size()), reinterpret_cast<const jbyte*>(icc.data()));
    return out;
}

// --- Long exposure (docs/25) ---------------------------------------------------------------------------------
extern "C" JNIEXPORT jlong JNICALL Java_app_nlg_core_engine_Developer_nativeStackBegin(JNIEnv* env, jclass, jstring ref,
                                                                                      jboolean trails, jboolean align,
                                                                                      jobjectArray error) {
    Utf r(env, ref);
    nlg_stack* st = nullptr;
    char message[512] = {};
    if (nlg_stack_begin(r.c, trails ? 1 : 0, align ? 1 : 0, &st, message, sizeof(message)) != NLG_OK) {
        env->SetObjectArrayElement(error, 0, env->NewStringUTF(message));
        return 0;
    }
    return reinterpret_cast<jlong>(st);
}

extern "C" JNIEXPORT jstring JNICALL Java_app_nlg_core_engine_Developer_nativeStackAdd(JNIEnv* env, jclass, jlong h,
                                                                                      jobject buffer, jint width,
                                                                                      jint height, jint row_stride,
                                                                                      jfloatArray black, jfloat white) {
    auto* data = static_cast<const uint16_t*>(env->GetDirectBufferAddress(buffer));
    if (!data) return env->NewStringUTF("no direct buffer");
    if (width <= 0 || height <= 0 || row_stride < width) return env->NewStringUTF("invalid image size");
    const int64_t needed = (int64_t(height - 1) * row_stride + width) * int64_t(sizeof(uint16_t));
    if (env->GetDirectBufferCapacity(buffer) < needed) return env->NewStringUTF("buffer too small");
    if (!black || env->GetArrayLength(black) < 4) return env->NewStringUTF("black level needs 4 values");
    float b[4] = {0, 0, 0, 0};
    env->GetFloatArrayRegion(black, 0, 4, b);
    char message[512] = {};
    if (nlg_stack_add(reinterpret_cast<nlg_stack*>(h), data, width, height, row_stride, b, white, message,
                        sizeof(message)) != NLG_OK)
        return env->NewStringUTF(message);
    return nullptr;
}

extern "C" JNIEXPORT jdoubleArray JNICALL Java_app_nlg_core_engine_Developer_nativeStackFinish(JNIEnv* env, jclass,
                                                                                              jlong h, jstring out,
                                                                                              jobjectArray error) {
    auto* st = reinterpret_cast<nlg_stack*>(h);
    Utf o(env, out);
    nlg_stack_info info{};
    char message[512] = {};
    const nlg_result r = nlg_stack_finish(st, o.c, &info, message, sizeof(message));
    nlg_stack_destroy(st);
    if (r != NLG_OK) {
        env->SetObjectArrayElement(error, 0, env->NewStringUTF(message));
        return nullptr;
    }
    const jdouble v[4] = {double(info.width), double(info.height), double(info.frames), info.mean_shift};
    jdoubleArray arr = env->NewDoubleArray(4);
    if (!arr) return nullptr;
    env->SetDoubleArrayRegion(arr, 0, 4, v);
    return arr;
}

extern "C" JNIEXPORT void JNICALL Java_app_nlg_core_engine_Developer_nativeStackDestroy(JNIEnv*, jclass, jlong h) {
    nlg_stack_destroy(reinterpret_cast<nlg_stack*>(h));
}

// --- Ghost image from one image (docs/26 §4) -------------------------------------------------------------------
extern "C" JNIEXPORT jboolean JNICALL Java_app_nlg_core_engine_Viewfinder_nativeSetGhostRgba(JNIEnv* env, jclass, jlong h,
                                                                                            jobject buffer, jint width,
                                                                                            jint height) {
    auto* data = static_cast<const uint8_t*>(env->GetDirectBufferAddress(buffer));
    if (!data || width <= 0 || height <= 0) return JNI_FALSE;
    if (env->GetDirectBufferCapacity(buffer) < int64_t(width) * int64_t(height) * 4) return JNI_FALSE;
    return nlg_viewfinder_set_ghost_rgba(handle(h), data, width, height) == NLG_OK ? JNI_TRUE : JNI_FALSE;
}

// --- Multiple exposure in the darkroom (docs/26 §6) ------------------------------------------------------
extern "C" JNIEXPORT jstring JNICALL Java_app_nlg_core_engine_DarkroomSession_nativeAddExposures(JNIEnv* env, jclass,
                                                                                                jlong h,
                                                                                                jobjectArray paths) {
    const jsize n = env->GetArrayLength(paths);
    std::vector<std::string> owned;
    std::vector<const char*> ptrs;
    if (!strings_of(env, paths, owned, ptrs)) return env->NewStringUTF("not enough memory");
    char message[512] = {};
    if (nlg_darkroom_add_exposures(reinterpret_cast<nlg_darkroom*>(h), ptrs.data(), int(n), message, sizeof(message)) !=
        NLG_OK)
        return env->NewStringUTF(message);
    return nullptr;
}

extern "C" JNIEXPORT jboolean JNICALL Java_app_nlg_core_engine_DarkroomSession_nativeSetModuleInputs(
    JNIEnv* env, jclass, jlong h, jstring module, jstring input, jfloatArray values) {
    auto set = [&](const char* m, const char* in, const float* v, int n) {
        return nlg_darkroom_set_module_inputs(reinterpret_cast<nlg_darkroom*>(h), m, in, v, n);
    };
    return module_inputs_from_java(env, module, input, values, set);
}
