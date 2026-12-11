// Benchmarks of the render paths (docs/12 §6): each bench_* case times one path, measures the peak main memory and
// hashes the output, so that a change can show "faster" or "less memory" and "same pixels" with numbers.
// Each case runs 1 warm-up and n timed repeats (NLG_BENCH_N=<n> overrides n) and prints one line:
//   BENCH name=<id> n=<n> ms_min=<x> ms_med=<x> ms_max=<x> peak_mb=<x> hash=<fnv64>
// Compare two runs with lab/tools/bench_compare.py (it exits with 1 when a hash differs).
// Limits:
// - On the emulator Vulkan runs on the Mac host (MoltenVK): only the ratio before/after on the same machine counts.
// - peak_mb is VmHWM above VmRSS at the start of a repeat (largest over the repeats). GPU memory of the emulator lives
//   in the host and is not counted.
// - hash is FNV-1a 64 over the output bytes. Random modules (grain) use a fixed frame, so the hash is stable. If the
//   repeats of one run disagree, the line says hash=nondet: compare that case by ΔE (parity, golden) instead.
// - ms of the viewfinder cases (bench_film_vf_*) is per frame (mean over kVfFrames frames per repeat).
#include <algorithm>
#include <array>
#include <chrono>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <functional>
#include <memory>
#include <string>
#include <tuple>
#include <vector>

#include "develop/bokeh.h"
#include "develop/denoise.h"
#include "develop/develop.h"
#include "develop/merge.h"
#include "develop/output.h"
#include "develop/raw.h"
#include "film/film_pass.h"
#include "film/passes.h"
#include "film/pack.h"
#include "film/view_bokeh.h"
#include "nlg_test.h"
#include "test_sets.h"
#include "vk/context.h"

using namespace nlg::develop;

namespace {

const std::string kRaw = std::string(kRoot) + "raw_ref";
const std::string kPacks = std::string(kRoot) + "packs";
const std::string kTables = std::string(kRoot) + "pack_ref/warm400_neutral";  // scan, factory settings
constexpr int kVfFrames = 20;

uint64_t fnv(const void* data, size_t bytes, uint64_t h = 1469598103934665603ull) {
    const auto* p = static_cast<const uint8_t*>(data);
    for (size_t i = 0; i < bytes; ++i) h = (h ^ p[i]) * 1099511628211ull;
    return h;
}
template <class T>
uint64_t fnv(const std::vector<T>& v, uint64_t h = 1469598103934665603ull) {
    return fnv(v.data(), v.size() * sizeof(T), h);
}

double status_mb(const char* key) {  // VmHWM or VmRSS of this process in MB
    std::ifstream f("/proc/self/status");
    for (std::string line; std::getline(f, line);)
        if (line.rfind(key, 0) == 0) return std::stod(line.substr(std::strlen(key))) / 1024.0;
    return 0.0;
}

int repeats(int n) {
    const char* env = std::getenv("NLG_BENCH_N");
    return env && std::atoi(env) > 0 ? std::atoi(env) : n;
}

// prepare: untimed set-up before each run (e.g. copy the input); run: the timed work, returns the output hash.
// per: number of frames in one run (ms are divided by it).
void bench(const char* name, int n, const std::function<void()>& prepare, const std::function<uint64_t()>& run,
           int per = 1) {
    n = repeats(n);
    const int failures = nlg::test::failures();
    prepare();
    const uint64_t first = run();  // warm-up: pipelines, caches, GPU clock
    if (nlg::test::failures() != failures) {
        std::printf("    BENCH %s: warm-up failed, no measurement\n", name);
        return;
    }
    std::vector<double> ms;
    double peak = 0.0;
    bool same = true;
    for (int i = 0; i < n; ++i) {
        prepare();
        std::ofstream("/proc/self/clear_refs") << "5";  // VmHWM back to the current VmRSS
        const double base = status_mb("VmRSS:");
        const auto t0 = std::chrono::steady_clock::now();
        const uint64_t h = run();
        ms.push_back(std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count() / per);
        peak = std::max(peak, status_mb("VmHWM:") - base);
        same = same && h == first;
    }
    std::sort(ms.begin(), ms.end());
    char hash[24];
    std::snprintf(hash, sizeof hash, "%016llx", static_cast<unsigned long long>(first));
    std::printf("BENCH name=%s n=%d ms_min=%.2f ms_med=%.2f ms_max=%.2f peak_mb=%.0f hash=%s\n", name, n, ms.front(),
                ms[ms.size() / 2], ms.back(), peak, same ? hash : "nondet");
}

// Development of a synthetic capture (lab tools/make_raw_vectors.py --large) with warm400 / neutral, factory settings
void bench_develop(const char* name, const std::string& dng, int n) {
    if (!std::ifstream(dng) || !std::ifstream(kPacks + "/index.json")) SKIP(dng + " or the pack is missing");
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err), err);
    {
        Developer dev;
        dev.use_context(&ctx);
        Request req;
        req.dng_path = dng;
        req.pack_dir = kPacks;
        req.film = "warm400";
        req.output = "neutral";
        Result last;
        bench(name, n, [] {}, [&] {
            Result res;
            CHECK_MSG(dev.develop(req, res, err), err);
            const uint64_t h = fnv(res.rgba);
            res.rgba = {};
            last = std::move(res);
            return h;
        });
        const RawTimings& t = last_raw_timings();
        std::printf("    %d × %d: raw %.0f, bake %.0f, film %.0f (upload %.0f, GPU %.0f) ms, %d strips; raw split: "
                    "read %.0f, demosaic %.0f, denoise %.0f, XYZ %.0f ms\n",
                    last.width, last.height, last.raw_ms, last.bake_ms, last.render_ms, last.upload_ms, last.gpu_ms,
                    last.tiles, t.read, t.demosaic, t.denoise, t.xyz);
    }
    nlg::vk::destroy_context(ctx);
}

// Checker scene: bright squares (highlights for halation and bloom) on a dark ground
std::vector<float> checker(int w, int h, float bright, float dark) {
    const float d65[3] = {0.9505f, 1.0f, 1.089f};
    std::vector<float> scene(size_t(w) * h * 3);
    for (int y = 0; y < h; ++y)
        for (int x = 0; x < w; ++x)
            for (int c = 0; c < 3; ++c)
                scene[(size_t(y) * w + x) * 3 + c] = d65[c] * (((x / 64 + y / 64) % 5 == 0) ? bright : dark);
    return scene;
}

// Viewfinder film chain without swapchain: 1440 × 1080 camera image (sRGB-encoded), read back as fp16
void bench_film_vf(const char* name, const std::function<void(nlg::preview::FilmSettings&)>& set, bool spec = false) {
    constexpr int w = 1440, h = 1080;
    if (!std::ifstream(kTables + "/manifest.json")) SKIP(kTables + " is missing");
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    nlg::preview::PreviewTables tables;
    CHECK_MSG(nlg::preview::load_from_directory(kTables, tables, err), err);
    {
        nlg::preview::FilmPass pass(ctx);
        CHECK_MSG(pass.create(tables, err), err);
        nlg::preview::FilmSettings s = pass.defaults();
        s.camera_input = true;
        s.frame = 0;  // fixed grain pattern
        set(s);
        pass.update(s);
        nlg::preview::OffscreenRenderer r(ctx, pass);
        r.set_specialize(spec);
        // camera input: values 0 … 1 (sRGB-encoded), not scene light
        std::vector<float> cam = checker(w, h, 0.95f, 0.2f);
        CHECK_MSG(r.set_input(cam, w, h, err), err);
        bench(name, 7, [] {}, [&] {
            const uint16_t* half = nullptr;
            for (int i = 0; i < kVfFrames; ++i) CHECK_MSG(r.render_half(half, err), err);
            return half ? fnv(half, size_t(w) * h * 4 * sizeof(uint16_t)) : 0;
        }, kVfFrames);
    }
    nlg::vk::destroy_context(ctx);
}

}  // namespace

TEST(bench_develop_12mp) { bench_develop("develop_12mp", kRaw + "/large_12mp/input.dng", 5); }

TEST(bench_develop_50mp) { bench_develop("develop_50mp", kRaw + "/large_50mp/input.dng", 3); }

// Burst merge of 4 frames at 12 MP (all in memory), written as a 16-bit DNG
TEST(bench_merge_burst4_12mp) {
    const std::string src = kRaw + "/large_12mp/input.dng", out = "/data/local/tmp/nlg_bench_merge.dng";
    if (!std::ifstream(src)) SKIP(src + " is missing");
    std::string err;
    bench("merge_burst4_12mp", 5, [] {}, [&] {
        MergeInfo mi;
        CHECK_MSG(merge_dngs(std::vector<std::string>(4, src), 0, out, mi, err), err);
        std::ifstream f(out, std::ios::binary);
        const std::vector<char> bytes((std::istreambuf_iterator<char>(f)), std::istreambuf_iterator<char>());
        return fnv(bytes);
    });
    std::remove(out.c_str());
}

// Demosaicing (MHC) of the 12 MP mosaic
TEST(bench_demosaic_12mp) {
    const std::string src = kRaw + "/large_12mp/input.dng";
    if (!std::ifstream(src)) SKIP(src + " is missing");
    RawImage raw;
    std::string err;
    CHECK_MSG(read_dng(src, raw, err), err);
    std::vector<float> rgb;
    bench("demosaic_12mp", 7, [&] { rgb = {}; }, [&] {
        demosaic_mhc(raw, rgb);
        return fnv(rgb);
    });
}

// Denoising of the demosaiced 12 MP image (noise model from the DNG, else estimated from the image)
TEST(bench_denoise_12mp) {
    const std::string src = kRaw + "/large_12mp/input.dng";
    if (!std::ifstream(src)) SKIP(src + " is missing");
    RawImage raw;
    std::string err;
    CHECK_MSG(read_dng(src, raw, err), err);
    std::vector<float> rgb, work;
    demosaic_mhc(raw, rgb);
    const auto model = noise_model(raw.tags, raw.pattern);
    bench("denoise_12mp", 5, [&] { work = rgb; }, [&] {
        denoise(work, raw.width, raw.height, model);
        return fnv(work);
    });
}

// Baking of one film from the pack (Pack::bake, the call of a film change); hash over all tables
TEST(bench_bake_warm400) {
    if (!std::ifstream(kPacks + "/index.json")) SKIP(kPacks + "/index.json is missing");
    nlg::preview::Pack pack;
    std::string err;
    CHECK_MSG(pack.open(kPacks, err), err);
    bench("bake_warm400", 7, [] {}, [&] {
        nlg::preview::PreviewTables t;
        CHECK_MSG(pack.bake("warm400", "neutral", 5503.0, t, err), err);
        uint64_t h = fnv(nullptr, 0);
        for (const auto& [key, table] : t.tables) h = fnv(table.data, fnv(key.data(), key.size(), h));
        return h;
    });
}

// Output stage of a 12 MP result (fp16 RGBA, rotated by 90°): JPEG-sized 8-bit RGBA with a resize to 8 MP (Lanczos 3),
// and TIFF 16 at full size (docs/49 DEV-05, DEV-12, DEV-17)
TEST(bench_encode_12mp) {
    constexpr int w = 4000, h = 3000;
    std::vector<uint16_t> half(size_t(w) * h * 4);
    for (int y = 0; y < h; ++y)
        for (int x = 0; x < w; ++x)
            for (int c = 0; c < 4; ++c)
                half[(size_t(y) * w + x) * 4 + c] =
                    nlg::preview::float_to_half(float(((x * 7 + y * 3 + c * 11) % 97) / 96.0 * 1.2));
    for (auto [name, format, mp] : {std::tuple{"encode_resize8mp_12mp", OutputFormat::Rgba8, 8.0},
                                    std::tuple{"encode_tiff16_12mp", OutputFormat::Tiff16, 0.0}}) {
        OutputOptions opt;
        opt.format = format;
        opt.megapixels = mp;
        std::vector<uint8_t> out;
        bench(name, 5, [] {}, [&] {
            int ow = 0, oh = 0;
            std::string err;
            CHECK_MSG(encode_output(half.data(), w, h, 6, opt, out, ow, oh, err), err);
            return fnv(out);
        });
    }
}

// Film pass of a 12 MP scene with halation and adjacency effects on, 8-bit sRGB result (photo path without raw stage)
TEST(bench_film_12mp) {
    constexpr int w = 4000, h = 3000;
    if (!std::ifstream(kTables + "/manifest.json")) SKIP(kTables + " is missing");
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    nlg::preview::PreviewTables tables;
    CHECK_MSG(nlg::preview::load_from_directory(kTables, tables, err), err);
    {
        nlg::preview::FilmPass pass(ctx);
        CHECK_MSG(pass.create(tables, err), err);
        nlg::preview::FilmSettings s = pass.defaults();
        s.halation = 1.0f;
        s.adjacency = 1.0f;
        s.frame = 0;
        pass.update(s);
        nlg::preview::OffscreenRenderer r(ctx, pass);
        CHECK_MSG(r.set_input(checker(w, h, 6.0f, 0.1f), w, h, err), err);
        std::vector<uint8_t> rgba;
        bench("film_12mp", 5, [] {}, [&] {
            CHECK_MSG(r.render_rgba8(rgba, nullptr, err), err);
            return fnv(rgba);
        });
    }
    nlg::vk::destroy_context(ctx);
}

// Film pass of a 12 MP scene with bloom on (scene_optics prepass, docs/49 MOD-02), photo path
TEST(bench_film_bloom_12mp) {
    constexpr int w = 4000, h = 3000;
    if (!std::ifstream(kTables + "/manifest.json")) SKIP(kTables + " is missing");
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    nlg::preview::PreviewTables tables;
    CHECK_MSG(nlg::preview::load_from_directory(kTables, tables, err), err);
    {
        nlg::preview::FilmPass pass(ctx);
        CHECK_MSG(pass.create(tables, err), err);
        nlg::preview::FilmSettings s = pass.defaults();
        s.bloom = 1.0f;
        s.frame = 0;
        pass.update(s);
        nlg::preview::OffscreenRenderer r(ctx, pass);
        CHECK_MSG(r.set_input(checker(w, h, 6.0f, 0.1f), w, h, err), err);
        std::vector<uint8_t> rgba;
        bench("film_bloom_12mp", 5, [] {}, [&] {
            CHECK_MSG(r.render_rgba8(rgba, nullptr, err), err);
            return fnv(rgba);
        });
    }
    nlg::vk::destroy_context(ctx);
}

// Film pass of a 12 MP scene with grain on and the grain scale of a 50 MP photo (4.4 µm per pixel: grain clouds over
// several pixels), photo path (the viewfinder runs without grain), fixed frame
TEST(bench_film_grain_12mp) {
    constexpr int w = 4000, h = 3000;
    if (!std::ifstream(kTables + "/manifest.json")) SKIP(kTables + " is missing");
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    nlg::preview::PreviewTables tables;
    CHECK_MSG(nlg::preview::load_from_directory(kTables, tables, err), err);
    {
        nlg::preview::FilmPass pass(ctx);
        CHECK_MSG(pass.create(tables, err), err);
        nlg::preview::FilmSettings s = pass.defaults();
        s.grain = 1.0f;
        s.um_per_px = 36000.0f / 8160.0f;
        s.frame = 0;
        pass.update(s);
        nlg::preview::OffscreenRenderer r(ctx, pass);
        CHECK_MSG(r.set_input(checker(w, h, 6.0f, 0.1f), w, h, err), err);
        std::vector<uint8_t> rgba;
        bench("film_grain_12mp", 5, [] {}, [&] {
            CHECK_MSG(r.render_rgba8(rgba, nullptr, err), err);
            return fnv(rgba);
        });
    }
    nlg::vk::destroy_context(ctx);
}

// Viewfinder frame with the factory settings of the film (grain on, fixed frame)
TEST(bench_film_vf_typical) { bench_film_vf("film_vf_typical", [](nlg::preview::FilmSettings&) {}); }

// MOD-14: the same frames with the film shader specialized to the modules that are on
TEST(bench_film_vf_typical_spec) { bench_film_vf("film_vf_typical_spec", [](nlg::preview::FilmSettings&) {}, true); }

static void set_many(nlg::preview::FilmSettings& s);

// Viewfinder frame with many modules on (as the golden case "everything", plus grain)
TEST(bench_film_vf_many) { bench_film_vf("film_vf_many", set_many); }
TEST(bench_film_vf_many_spec) { bench_film_vf("film_vf_many_spec", set_many, true); }

static void set_many(nlg::preview::FilmSettings& s) {
    [](nlg::preview::FilmSettings& s) {
        s.vignette_ev = -1.5f;
        s.vignette_shape = 0.7f;
        s.halation = 1.0f;
        s.adjacency = 1.0f;
        s.lateral_ca = 20.0f;
        s.bloom = 0.5f;
        s.split_shadow_hue = 220.0f;
        s.split_shadow = 0.8f;
        s.split_high_hue = 45.0f;
        s.split_high = 0.6f;
        s.fringe = 0.8f;
        s.fringe_width_um = 30.0f;
        s.misreg_r_x_um = 8.0f;
        s.misreg_b_y_um = -6.0f;
        s.cross_shadow = 0.7f;
        s.cross_shadow_hue = 120.0f;
        s.fade = 0.6f;
        s.yellowing = 0.5f;
        s.paper_texture = 0.8f;
        s.dust = 0.8f;
        s.scratches = 0.7f;
        s.highlights = 2.0f;
        s.matte = 0.5f;
        s.grain = 1.0f;
    }(s);
}

// Viewfinder frame with one lens module of docs/47 and docs/48 on (MOD-04: cost per module in the viewfinder)
TEST(bench_film_vf_lens) {
    bench_film_vf("film_vf_lens_off", [](nlg::preview::FilmSettings&) {});
    bench_film_vf("film_vf_coma", [](nlg::preview::FilmSettings& s) { s.coma_amount = 1.0f; });
    bench_film_vf("film_vf_lens_ghosts", [](nlg::preview::FilmSettings& s) { s.lens_ghosts_amount = 1.0f; });
    bench_film_vf("film_vf_anamorphic", [](nlg::preview::FilmSettings& s) { s.anamorphic_amount = 1.0f; });
    bench_film_vf("film_vf_motion_blur", [](nlg::preview::FilmSettings& s) { s.motion_blur_length = 0.05f; });
    bench_film_vf("film_vf_zoom_burst", [](nlg::preview::FilmSettings& s) {
        s.zoom_burst_amount = 0.5f;
        s.zoom_burst_protect = 0.5f;
    });
    bench_film_vf("film_vf_prism", [](nlg::preview::FilmSettings& s) { s.prism_amount = 1.0f; });
}

// Film change (FILM-14): FilmPass::create with tables already baked (texture uploads, descriptor set, shader module)
TEST(bench_film_create) {
    if (!std::ifstream(kTables + "/manifest.json")) SKIP(kTables + " is missing");
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    nlg::preview::PreviewTables tables;
    CHECK_MSG(nlg::preview::load_from_directory(kTables, tables, err), err);
    bench("film_create", 7, [] {}, [&] {
        nlg::preview::FilmPass pass(ctx);
        CHECK_MSG(pass.create(tables, err), err);
        return uint64_t(0);
    });
    nlg::vk::destroy_context(ctx);
}

// Viewfinder CPU per frame (VF-13): FilmPass::update (runs twice per frame) and the module input lookup by name
TEST(bench_film_update) {
    if (!std::ifstream(kTables + "/manifest.json")) SKIP(kTables + " is missing");
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    nlg::preview::PreviewTables tables;
    CHECK_MSG(nlg::preview::load_from_directory(kTables, tables, err), err);
    {
        nlg::preview::FilmPass pass(ctx);
        CHECK_MSG(pass.create(tables, err), err);
        nlg::preview::FilmSettings s = pass.defaults();
        s.camera_input = true;
        const float px[2] = {1440.0f, 1080.0f};
        bench("film_update", 7, [] {}, [&] { for (int i = 0; i < 1000; ++i) pass.update(s); return uint64_t(0); }, 1000);
        bench("film_module_input", 7, [] {}, [&] {
            for (int i = 0; i < 1000; ++i) pass.set_module_inputs("multi_exposure", "image_px", px, 2);
            return uint64_t(0);
        }, 1000);
    }
    nlg::vk::destroy_context(ctx);
}

// Viewfinder bokeh (VF-08): rebuild of the layers at 1440 × 1080 when the reach leaves its step, as after a new depth
// estimate; the f-number alternates, so every prepare rebuilds (27 kernels, two blocking uploads). ms per rebuild.
TEST(bench_vf_bokeh_rebuild) {
    constexpr uint32_t w = 1440, h = 1080;
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err), err);
    {
        const VkImageUsageFlags usage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
        nlg::vk::Image scene, out;
        CHECK_MSG(nlg::vk::create_image(ctx, nlg::vk::ImageKind::Tex2D, VK_FORMAT_R16G16B16A16_SFLOAT, w, h, 1, usage,
                                        scene, err), err);
        CHECK_MSG(nlg::vk::create_image(ctx, nlg::vk::ImageKind::Tex2D, VK_FORMAT_R16G16B16A16_SFLOAT, w, h, 1, usage,
                                        out, err), err);
        nlg::preview::ViewBokeh vb(ctx);
        nlg::preview::ViewBokehParams p;
        p.on = true;
        p.depth_w = 518;
        p.depth_h = 389;
        p.depth.resize(size_t(p.depth_w) * p.depth_h);
        for (int y = 0; y < p.depth_h; ++y)
            for (int x = 0; x < p.depth_w; ++x)
                p.depth[size_t(y) * p.depth_w + x] = 0.1f + 0.8f * float(x) / float(p.depth_w);
        p.lca_um = 60.0f;
        int gen = 0;
        bench("vf_bokeh_rebuild", 7, [] {}, [&] {
            for (int i = 0; i < 10; ++i) {
                p.f_number = (gen % 2) ? 1.4f : 2.0f;
                p.generation = ++gen;
                CHECK_MSG(vb.prepare(w, h, 25.0f, p, scene.view, out.view, err) && vb.active(), err);
            }
            return uint64_t(0);
        }, 10);
        nlg::vk::destroy_image(ctx, scene);
        nlg::vk::destroy_image(ctx, out);
    }
    nlg::vk::destroy_context(ctx);
}

// Darkroom (RAW-12, KT-04): 12 MP capture, preview 1360 px. darkroom_open: open (raw stage, preview image);
// darkroom_open_detail: first open_detail of a fresh session; darkroom_detail_<f>: render_detail of a region of
// f × (1344 × 1000) per side (box of the darkroom screen), the first render (pass, upload) is the warm-up.
TEST(bench_darkroom) {
    const std::string dng = kRaw + "/large_12mp/input.dng";
    if (!std::ifstream(dng) || !std::ifstream(kPacks + "/index.json")) SKIP(dng + " or the pack is missing");
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err), err);
    {
        Developer dev;
        dev.use_context(&ctx);
        std::unique_ptr<DarkroomSession> s;
        auto open = [&] {
            s = std::make_unique<DarkroomSession>(dev);
            CHECK_MSG(s->open(dng, 1360, Meter::Center, err), err);
        };
        bench("darkroom_open", 3, [&] { s.reset(); }, [&] {
            open();
            return fnv(s->scene().xyz);
        });
        bench("darkroom_open_detail", 3, open, [&] {
            CHECK_MSG(s->open_detail(3360, 2500, err), err);
            return uint64_t(0);
        });
        CHECK_MSG(s->set_look(kPacks, "warm400", "neutral", 0.0, {}, err), err);
        for (const auto& [name, f] : {std::pair{"darkroom_detail_2.5", 2.5}, std::pair{"darkroom_detail_1.58", 1.58}}) {
            CHECK_MSG(s->open_detail(int(1344 * f), int(1000 * f), err), err);
            std::vector<uint8_t> rgba;
            int ox = 0, oy = 0;
            bench(name, 7, [] {}, [&] {
                CHECK_MSG(s->render_detail(nullptr, 200, 200, rgba, ox, oy, err), err);
                return fnv(rgba);
            });
        }
        // New region size (e.g. sized from the zoom): new pass and upload of the full image, then one render
        int k = 0;
        bench("darkroom_detail_resize", 5, [] {}, [&] {
            const double f = (k++ % 2) ? 1.58 : 1.6;
            CHECK_MSG(s->open_detail(int(1344 * f), int(1000 * f), err), err);
            std::vector<uint8_t> rgba;
            int ox = 0, oy = 0;
            CHECK_MSG(s->render_detail(nullptr, 200, 200, rgba, ox, oy, err), err);
            return uint64_t(0);
        });
        s.reset();
    }
    nlg::vk::destroy_context(ctx);
}

// GPU bokeh of a 12 MP image: highlight grid, depth from near (left) to far (right), focus at the right
TEST(bench_bokeh_gpu_12mp) {
    constexpr int w = 4000, h = 3000;
    std::vector<float> scene(size_t(w) * h * 3);
    for (int y = 0; y < h; ++y)
        for (int x = 0; x < w; ++x)
            for (int c = 0; c < 3; ++c)
                scene[(size_t(y) * w + x) * 3 + c] = ((x / 123 + y / 97) % 7 == 0 ? 4.0f : 0.1f) + 0.05f * float(c);
    const std::string depth = "/data/local/tmp/nlg_bench_bokeh.depth";
    {  // depth map format NLGD version 1, fp16 (as in bokeh_gpu_bands_with_viewfinder_equal_whole)
        std::ofstream f(depth, std::ios::binary);
        const uint16_t dw = 64, dh = 48, version = 1;
        const uint8_t kind = 1;
        f.write("NLGD", 4);
        f.write(reinterpret_cast<const char*>(&version), 2);
        f.write(reinterpret_cast<const char*>(&dw), 2);
        f.write(reinterpret_cast<const char*>(&dh), 2);
        f.write(reinterpret_cast<const char*>(&kind), 1);
        for (int y = 0; y < dh; ++y)
            for (int x = 0; x < dw; ++x) {
                const uint16_t half = nlg::preview::float_to_half(1.0f - float(x) / float(dw - 1));
                f.write(reinterpret_cast<const char*>(&half), 2);
            }
    }
    BokehOptions o;
    o.on = true;
    o.depth_path = depth;
    o.f_number = 1.4f;
    o.focal_mm = 50.0f;
    o.focus_x = 0.9f;
    o.focus_y = 0.5f;
    o.blades = 6;
    o.roundness = 0.6f;
    std::string err;
    nlg::vk::Context ctx;
    CHECK_MSG(nlg::vk::create_context(ctx, err), err);
    std::vector<float> work;
    // 1.2 µm per pixel: the same blur relative to the image as 4 µm at 1200 px in the bands test
    bench("bokeh_gpu_12mp", 5, [&] { work = scene; }, [&] {
        bool gpu = false;
        CHECK_MSG(apply_bokeh(work, w, h, 1, 1.2f, o, err, &ctx, &gpu), err);
        CHECK_MSG(gpu, "GPU path not used");
        return fnv(work);
    });
    nlg::vk::destroy_context(ctx);
    std::remove(depth.c_str());
}

// MOD-14: cold compile of the film pipeline for module sets the driver has not seen yet (random extra
// modules on, seed from the clock), and for the generic pipeline (all constants true; mostly cached by the driver)
TEST(bench_film_pipeline_new_set) {
    if (!std::ifstream(kTables + "/manifest.json")) SKIP(kTables + " is missing");
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    nlg::preview::PreviewTables tables;
    CHECK_MSG(nlg::preview::load_from_directory(kTables, tables, err), err);
    {
        nlg::preview::FilmPass pass(ctx);
        CHECK_MSG(pass.create(tables, err), err);
        VkShaderModule vert = VK_NULL_HANDLE;
        VkRenderPass rp = VK_NULL_HANDLE;
        VkDescriptorSetLayout set0 = VK_NULL_HANDLE;
        VkPipelineLayout layout = VK_NULL_HANDLE;
        const unsigned char* vcode = nullptr;
        size_t vsize = 0;
        nlg::preview::FilmPass::vertex_code(vcode, vsize);
        CHECK_MSG(nlg::preview::make_module(ctx, vcode, vsize, vert, err), err);
        CHECK_MSG(nlg::preview::make_color_pass(ctx, VK_FORMAT_R16G16B16A16_SFLOAT, rp, err), err);
        VkDescriptorSetLayoutBinding b0{0, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK_SHADER_STAGE_FRAGMENT_BIT, nullptr};
        VkDescriptorSetLayoutCreateInfo dslci{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO};
        dslci.bindingCount = 1;
        dslci.pBindings = &b0;
        CHECK(vkCreateDescriptorSetLayout(ctx.device, &dslci, nullptr, &set0) == VK_SUCCESS);
        VkDescriptorSetLayout layouts[2] = {set0, pass.set_layout()};
        VkPushConstantRange pcr{VK_SHADER_STAGE_VERTEX_BIT, 0, 32};
        VkPipelineLayoutCreateInfo plci{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};
        plci.setLayoutCount = 2;
        plci.pSetLayouts = layouts;
        plci.pushConstantRangeCount = 1;
        plci.pPushConstantRanges = &pcr;
        CHECK(vkCreatePipelineLayout(ctx.device, &plci, nullptr, &layout) == VK_SUCCESS);
        uint64_t seed = uint64_t(std::chrono::steady_clock::now().time_since_epoch().count());
        auto build = [&](const char* name, bool generic, int extra) {
            std::vector<double> ms;
            for (int i = 0; i < 5; ++i) {
                std::array<VkBool32, nlg::preview::kModuleHookCount> on{};
                on[size_t(nlg::preview::kModule_grain)] = on[size_t(nlg::preview::kModule_halation)] =
                    on[size_t(nlg::preview::kModule_adjacency)] = VK_TRUE;
                for (int e = 0; e < extra; ++e) {
                    seed = seed * 6364136223846793005ull + 1442695040888963407ull;
                    on[size_t((seed >> 33) % nlg::preview::kModuleHookCount)] = VK_TRUE;
                }
                const nlg::preview::ModuleSpecialization spec(on);
                VkPipeline p = VK_NULL_HANDLE;
                const auto t0 = std::chrono::steady_clock::now();
                CHECK_MSG(nlg::preview::make_fullscreen_pipeline(ctx, vert, pass.fragment_shader(), rp, layout, p, err,
                                                                 nlg::preview::Blend::None, 1,
                                                                 generic ? nullptr : &spec.info), err);
                ms.push_back(std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count());
                vkDestroyPipeline(ctx.device, p, nullptr);
            }
            std::sort(ms.begin(), ms.end());
            std::printf("BENCH name=%s n=5 ms_min=%.2f ms_med=%.2f ms_max=%.2f peak_mb=0 hash=0000000000000000\n", name,
                        ms.front(), ms[2], ms.back());
        };
        const VkPipelineCache cache = ctx.pipeline_cache;
        ctx.pipeline_cache = VK_NULL_HANDLE;
        build("film_pipeline_cold_generic", true, 0);
        build("film_pipeline_cold_new_set3", false, 3);
        build("film_pipeline_cold_new_set12", false, 12);
        ctx.pipeline_cache = cache;
        vkDestroyPipelineLayout(ctx.device, layout, nullptr);
        vkDestroyDescriptorSetLayout(ctx.device, set0, nullptr);
        vkDestroyRenderPass(ctx.device, rp, nullptr);
        vkDestroyShaderModule(ctx.device, vert, nullptr);
    }
    nlg::vk::destroy_context(ctx);
}
