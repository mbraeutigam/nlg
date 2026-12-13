// Development parity (docs/12 §6, M3): DNG → engine against the lab chain with the same pack tables.
// Threshold: ΔE2000 mean ≤ 0.3, p95 ≤ 1.0.
#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <limits>
#include <thread>

#include "color_util.h"
#include "util/activity.h"
#include "develop/denoise.h"
#include "develop/develop.h"
#include "util/json.h"
#include "nlg_test.h"
#include "vk/context.h"

using namespace nlg::develop;

namespace {

// Local errors (docs/49 TST-04): 1.5 × the largest value of all captures, measured on the emulator 2026-12-10
// (p99.9 0.745, max 1.151, rggb_d65)
constexpr double kDevelopP999 = 1.12, kDevelopMax = 1.73;

const std::string kRawDir = "/data/local/tmp/nlg_data/raw_ref";
const std::string kPackDir = "/data/local/tmp/nlg_data/packs";
// The capture of the emulator camera (CaptureEndToEndTest) is optional local data
constexpr const char* kNoEmulatorCapture = "emulator capture is missing (lab/data/test/emulator_raw.dng, not in git)";

void check_develop_case(Developer& dev, const std::string& name) {
    const std::string dir = kRawDir + "/" + name;
    if (!std::ifstream(dir + "/info.json")) {
        ::nlg::test::skip(dir + " is missing", name == "emulator");  // the emulator capture is optional
        return;
    }
    nlg::json::Value info;
    std::string err;
    CHECK_MSG(nlg::test::read_json(dir + "/info.json", info, err), err);
    for (const auto& pair : info["develop"].array) {
        const std::string fo = pair.str();
        const std::string film = fo.substr(0, fo.find('/')), output = fo.substr(fo.find('/') + 1);
        Request req;
        req.dng_path = dir + "/input.dng";
        req.pack_dir = kPackDir;
        req.film = film;
        req.output = output;
        req.no_grain = true;
        req.keep_linear = true;
        {  // defaults of the film, but without factory lateral CA: only the engine computes it (docs/33 §3.1)
            DarkroomSession session(dev);
            CHECK_MSG(session.open(req.dng_path, 256, Meter::Center, err), err);
            CHECK_MSG(session.set_look(kPackDir, film, output, 0.0, {}, err), err);
            req.settings = session.defaults();
            req.settings.lateral_ca = 0.0f;
            // Bloom (factory default of some films, docs/45): the lab reference (make_raw_vectors) computes with the
            // module default scene_optics.bloom = 0, not with the factory default of the film
            req.settings.bloom = 0.0f;
            req.has_settings = true;
        }
        Result res;
        CHECK_MSG(dev.develop(req, res, err), name + " " + fo + ": " + err);
        CHECK_MSG(!res.linear.empty(), name + " " + fo + ": no linear output");
        if (res.linear.empty()) continue;
        std::vector<float> ref;
        CHECK(nlg::test::read_floats(dir + "/develop_" + film + "_" + output + ".bin", ref));
        CHECK_MSG(ref.size() == res.linear.size(), name + " " + fo + ": size");
        if (ref.size() != res.linear.size()) continue;
        {  // non-finite values and negative light are invisible to ΔE (to_lab clamps below 0), docs/49 TST-10
            size_t bad = 0;
            float lo_out = 0.0f, lo_ref = 0.0f;
            for (float v : res.linear) {
                if (!std::isfinite(v)) ++bad;
                else lo_out = std::min(lo_out, v);
            }
            for (float v : ref)
                if (std::isfinite(v)) lo_ref = std::min(lo_ref, v);
            CHECK_MSG(bad == 0, name + " " + fo + ": " + std::to_string(bad) + " non-finite values");
            CHECK_MSG(lo_out >= 1.5f * lo_ref - 1e-3f, name + " " + fo + ": minimum below the lab minimum");
        }
        const size_t n = ref.size() / 3;
        std::vector<double> de(n);
        double sum = 0.0;
        for (size_t i = 0; i < n; ++i) {
            double la[3], lb[3];
            nlg::test::to_lab(&res.linear[i * 3], la);
            nlg::test::to_lab(&ref[i * 3], lb);
            de[i] = nlg::test::delta_e2000(la, lb);
            sum += de[i];
        }
        std::vector<double> sorted = de;
        std::sort(sorted.begin(), sorted.end());
        const double mean = sum / double(n), p95 = sorted[size_t(0.95 * double(n - 1))], worst = sorted.back();
        const double p999 = sorted[size_t(0.999 * double(n - 1))];
        std::printf("    %-20s %-24s ΔE2000 mean %.3f  p95 %.3f  p99.9 %.3f  max %.3f  "
                    "(RAW %.0f ms, bake %.0f ms, film %.0f ms)\n",
                    name.c_str(), fo.c_str(), mean, p95, p999, worst, res.raw_ms, res.bake_ms, res.render_ms);
        CHECK_MSG(mean <= 0.3 && p95 <= 1.0, name + " " + fo + ": parity");
        CHECK_MSG(p999 <= kDevelopP999 && worst <= kDevelopMax, name + " " + fo + ": local error (p99.9 or max)");
        CHECK(res.rgba.size() == n * 4);
    }
}

}  // namespace

TEST(develop_matches_lab) {
    if (!std::ifstream(kPackDir + "/index.json")) {
        ::nlg::test::skip("pack is missing");
        return;
    }
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err), err);
    {
        Developer dev;
        dev.use_context(&ctx);
        check_develop_case(dev, "rggb_d65");
        check_develop_case(dev, "bggr_tungsten_crop");
        check_develop_case(dev, "emulator");
        Result res;
        Request bad;
        bad.dng_path = kRawDir + "/missing.dng";
        bad.pack_dir = kPackDir;
        CHECK(!dev.develop(bad, res, err));
    }
    nlg::vk::destroy_context(ctx);
}

TEST(darkroom_proxy_matches_lab) {
    const std::string dir = kRawDir + "/emulator";
    if (!std::ifstream(kPackDir + "/index.json")) SKIP("pack is missing");
    if (!std::ifstream(dir + "/info.json")) SKIP_OPTIONAL(kNoEmulatorCapture);
    nlg::json::Value info;
    std::string err;
    CHECK_MSG(nlg::test::read_json(dir + "/info.json", info, err), err);
    const auto& proxy = info["proxy"];
    if (proxy.is_null()) SKIP("emulator capture has no proxy reference");
    nlg::vk::Context ctx;
    CHECK_MSG(nlg::vk::create_context(ctx, err), err);
    {
        Developer dev;
        dev.use_context(&ctx);
        DarkroomSession session(dev);
        auto t0 = std::chrono::steady_clock::now();
        CHECK_MSG(session.open(dir + "/input.dng", int(proxy["maxSize"].num()), Meter::Center, err), err);
        const double open_ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
        CHECK(session.scene().width == int(proxy["width"].num()) &&
              session.scene().height == int(proxy["height"].num()));
        for (const auto& look : proxy["looks"].array) {
            nlg::preview::BakeOptions opt;
            for (const auto& f : look["filters"].array) opt.filters.push_back(f.str());
            if (!look["aging"].is_null()) opt.aging = look["aging"].str();
            opt.cross = look["cross"].flag();
            t0 = std::chrono::steady_clock::now();
            CHECK_MSG(session.set_look(kPackDir, look["film"].str(), look["output"].str(), look["cct"].num(), opt, err),
                      err);
            const double bake_ms =
                std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
            std::vector<float> lin;
            std::vector<uint8_t> rgba;
            t0 = std::chrono::steady_clock::now();
            CHECK_MSG(session.render(nullptr, true, &lin, rgba, err), err);
            const double render_ms =
                std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
            std::vector<float> ref;
            CHECK(nlg::test::read_floats(dir + "/" + look["file"].str(), ref));
            CHECK(ref.size() == lin.size());
            if (ref.size() != lin.size()) continue;
            const size_t n = ref.size() / 3;
            std::vector<double> de(n);
            double sum = 0.0;
            for (size_t i = 0; i < n; ++i) {
                double la[3], lb[3];
                nlg::test::to_lab(&lin[i * 3], la);
                nlg::test::to_lab(&ref[i * 3], lb);
                sum += de[i] = nlg::test::delta_e2000(la, lb);
            }
            std::sort(de.begin(), de.end());
            const double mean = sum / double(n), p95 = de[size_t(0.95 * double(n - 1))];
            std::printf("    Preview image %s/%s: ΔE2000 mean %.3f p95 %.3f "
                        "(open %.0f ms, bake %.0f ms, render %.0f ms)\n",
                        look["film"].str().c_str(), look["output"].str().c_str(), mean, p95, open_ms, bake_ms,
                        render_ms);
            CHECK_MSG(mean <= 0.3 && p95 <= 1.0, "preview image " + look["film"].str());
        }
        // Controls act without a new bake: +1 EV makes the center brighter
        std::vector<float> a, b;
        std::vector<uint8_t> ra, rb;
        nlg::preview::FilmSettings s = session.defaults();
        CHECK(session.render(&s, true, &a, ra, err));
        s.ev += 1.0f;
        const auto t1 = std::chrono::steady_clock::now();
        CHECK(session.render(&s, true, &b, rb, err));
        std::printf("    Control (+1 EV), re-render: %.0f ms\n",
                    std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t1).count());
        double ya = 0.0, yb = 0.0;
        for (size_t i = 1; i < a.size(); i += 3) {
            ya += a[i];
            yb += b[i];
        }
        CHECK(yb > ya * 1.1);
        // Encoded directly into the target buffer: byte-identical to the detour via the vector; buffer too small before
        // drawing
        std::vector<uint8_t> direct(rb.size() + 16, 7);
        CHECK_MSG(session.render_into(&s, true, direct.data(), direct.size(), err), err);
        CHECK(std::equal(rb.begin(), rb.end(), direct.begin()));
        CHECK(direct.back() == 7);  // nothing written behind the image
        std::vector<uint8_t> small(rb.size() - 1, 7);
        err.clear();
        CHECK(!session.render_into(&s, true, small.data(), small.size(), err));
        CHECK(err == "buffer too small");
        CHECK(std::all_of(small.begin(), small.end(), [](uint8_t v) { return v == 7; }));
    }
    nlg::vk::destroy_context(ctx);
}

// Darkroom with format (aspect, zoom): preview image and region show, like the photo, only output_crop, for every
// orientation in the format of the photo (2026-11-21: 3:2 landscape showed the whole 4:3 image in the darkroom).
TEST(darkroom_crops_like_output) {
    const std::string dir = kRawDir + "/rggb_d65";  // synthetic, 454 × 306
    if (!std::ifstream(dir + "/input.dng") || !std::ifstream(kPackDir + "/index.json")) {
        ::nlg::test::skip("test capture or pack is missing");
        return;
    }
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err), err);
    {
        Developer dev;
        dev.use_context(&ctx);
        DarkroomSession whole(dev);
        CHECK_MSG(whole.open(dir + "/input.dng", 640, Meter::Center, err), err);
        CHECK_MSG(whole.set_look(kPackDir, "warm400", "neutral", 5500.0, {}, err), err);
        const int sw = whole.scene().width, sh = whole.scene().height;
        CHECK(whole.width() == sw && whole.height() == sh);
        // Halation, adjacency effects and bloom off: their scale follows the crop (DEV-02), the pixels of the crop are
        // then no longer those of the whole image
        nlg::preview::FilmSettings flat = whole.defaults();
        flat.halation = flat.adjacency = flat.bloom = 0.0f;
        std::vector<float> lw;
        std::vector<uint8_t> rw;
        CHECK_MSG(whole.render(&flat, true, &lw, rw, err), err);
        struct Case { double aspect, zoom, format_mm; };
        for (const Case cs : {Case{1.5, 1.0, 36.0}, Case{1.0, 1.0, 56.0}, Case{1.5, 2.0, 36.0}}) {
            DarkroomSession session(dev);
            CHECK_MSG(session.open(dir + "/input.dng", 640, Meter::Center, err, {}, cs.aspect, cs.zoom, cs.format_mm),
                      err);
            CHECK_MSG(session.set_look(kPackDir, "warm400", "neutral", 5500.0, {}, err), err);
            CHECK(session.scene().width == sw && session.scene().height == sh);  // scene stays whole (bokeh, multiple)
            const Rect r = output_crop(sw, sh, cs.aspect, cs.zoom);
            CHECK(session.width() == r.w && session.height() == r.h);
            // Orientation 1, 3 (landscape) and 6, 8 (portrait): upright in the format of the photo
            for (const int o : {1, 3, 6, 8}) {
                const bool swap = o == 6 || o == 8;
                const int uw = swap ? session.height() : session.width(),
                          uh = swap ? session.width() : session.height();
                const Rect u = output_crop(swap ? sh : sw, swap ? sw : sh, cs.aspect, cs.zoom);
                CHECK_MSG(uw == u.w && uh == u.h, "Orientation " + std::to_string(o));
                CHECK_MSG(std::abs(double(std::max(uw, uh)) / std::min(uw, uh) - std::max(cs.aspect, 1.0)) < 0.01,
                          "Format at orientation " + std::to_string(o));
            }
            // Pixels: exactly the crop of the whole preview image
            std::vector<float> lc;
            std::vector<uint8_t> rc;
            CHECK_MSG(session.render(&flat, true, &lc, rc, err), err);
            CHECK(rc.size() == size_t(r.w) * r.h * 4 && lc.size() == size_t(r.w) * r.h * 3);
            bool same = rc.size() == size_t(r.w) * r.h * 4;
            for (int y = 0; same && y < r.h; ++y)
                same = std::equal(rc.begin() + ptrdiff_t(size_t(y) * r.w * 4),
                                  rc.begin() + ptrdiff_t(size_t(y + 1) * r.w * 4),
                                  rw.begin() + ptrdiff_t((size_t(r.y + y) * sw + r.x) * 4));
            CHECK_MSG(same, "Preview image = crop of the whole image");
            std::vector<uint8_t> direct(rc.size() + 16, 7);
            CHECK_MSG(session.render_into(&flat, true, direct.data(), direct.size(), err), err);
            CHECK(std::equal(rc.begin(), rc.end(), direct.begin()) && direct.back() == 7);
            std::vector<uint8_t> small(rc.size() - 1, 7);
            err.clear();
            CHECK(!session.render_into(nullptr, true, small.data(), small.size(), err) && err == "buffer too small");
            // Region at full resolution: the same crop of the whole image
            CHECK_MSG(session.open_detail(64, 64, err), err);
            CHECK_MSG(whole.open_detail(64, 64, err), err);
            const Rect f = output_crop(whole.detail_width(), whole.detail_height(), cs.aspect, cs.zoom);
            CHECK(session.detail_width() == f.w && session.detail_height() == f.h);
            // Film scale (DEV-02): like Developer::develop, format over the long side of the crop at full resolution;
            // the preview image at the same scale relative to the image
            const double um_photo = cs.format_mm * 1000.0 / std::max(f.w, f.h);
            const double um_preview = um_photo * std::max(f.w, f.h) / std::max(r.w, r.h);
            CHECK_MSG(std::fabs(session.detail_um() / um_photo - 1.0) < 1e-6, std::to_string(session.detail_um()));
            CHECK_MSG(std::fabs(session.preview_um() / um_preview - 1.0) < 1e-6, std::to_string(session.preview_um()));
            std::printf("    Format %.2f, zoom %.1f: preview image %d × %d of %d × %d, full %d × %d\n", cs.aspect,
                        cs.zoom, r.w, r.h, sw, sh, f.w, f.h);
        }
    }
    nlg::vk::destroy_context(ctx);
}

// docs/49 RAW-12: open keeps the raw stage at full resolution; open_detail must not read the file again and must give
// the same region image as a second full development (same exposure as the preview image, same crop)
TEST(darkroom_detail_from_kept_raw_stage) {
    const std::string src = kRawDir + "/noisy_large/input.dng";  // 1362 × 918 with NoiseProfile: preview factor 3
    if (!std::ifstream(src)) SKIP("noisy_large is missing");
    const std::string tmp = "/data/local/tmp/nlg_raw12.dng";
    {
        std::ifstream in(src, std::ios::binary);
        std::ofstream out(tmp, std::ios::binary);
        out << in.rdbuf();
    }
    const double aspect = 1.0, zoom = 1.25;
    Developer dev;
    DarkroomSession session(dev);
    std::string err;
    CHECK_MSG(session.open(tmp, 640, Meter::Center, err, {}, aspect, zoom), err);
    std::remove(tmp.c_str());  // open_detail must work from the kept stage
    const auto t0 = std::chrono::steady_clock::now();
    CHECK_MSG(session.open_detail(256, 256, err), err);
    const double detail_ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
    RawImage raw;
    Scene full;
    const auto t1 = std::chrono::steady_clock::now();
    CHECK_MSG(read_dng(src, raw, err) && develop_scene(raw, Meter::Center, full, err), err);
    const double again_ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t1).count();
    std::printf("    open_detail %.0f ms (read and develop again: %.0f ms)\n", detail_ms, again_ms);
    const double k = session.scene().meter_scale / full.meter_scale;
    const Rect fc = output_crop(full.width, full.height, aspect, zoom);
    const Scene& d = session.detail_scene();
    CHECK(d.width == fc.w && d.height == fc.h && d.meter_scale == session.scene().meter_scale);
    bool same = d.xyz.size() == size_t(fc.w) * fc.h * 3;
    for (int y = 0; same && y < fc.h; ++y)
        for (int i = 0; same && i < fc.w * 3; ++i)
            same = d.xyz[size_t(y) * fc.w * 3 + i] == float(full.xyz[(size_t(fc.y + y) * full.width + fc.x) * 3 + i] * k);
    CHECK_MSG(same, "region image = second full development");
}

// Photo and darkroom take over all controls, also strength and the blocks from docs/33 (2026-11-07: were missing,
// acted only in the viewfinder). Per control: the result must change relative to the defaults.
TEST(develop_applies_all_settings) {
    const std::string dir = kRawDir + "/emulator";
    if (!std::ifstream(kPackDir + "/index.json")) SKIP("pack is missing");
    if (!std::ifstream(dir + "/input.dng")) SKIP_OPTIONAL(kNoEmulatorCapture);
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err), err);
    {
        Developer dev;
        dev.use_context(&ctx);
        auto mean_diff = [](const std::vector<float>& a, const std::vector<float>& b) {
            if (a.size() != b.size() || a.empty()) return -1.0;
            double d = 0.0;
            for (size_t i = 0; i < a.size(); ++i) d += std::fabs(double(a[i]) - double(b[i]));
            return d / double(a.size());
        };
        using Set = void (*)(nlg::preview::FilmSettings&);
        const std::pair<const char*, Set> cases[] = {
            {"Strength 0", [](nlg::preview::FilmSettings& s) { s.strength = 0.0f; }},
            {"Lateral CA", [](nlg::preview::FilmSettings& s) { s.lateral_ca = 20.0f; }},
            {"Vignette", [](nlg::preview::FilmSettings& s) { s.vignette_ev = 1.5f; }},
            {"Color fringing (edges)",
             [](nlg::preview::FilmSettings& s) {
                 s.fringe = 1.0f;
                 s.fringe_mode = 1.0f;
                 s.fringe_width_um = 80.0f;
             }},
            {"Color crossover", [](nlg::preview::FilmSettings& s) { s.cross_shadow = 1.0f; }},
            {"Fading", [](nlg::preview::FilmSettings& s) { s.fade = 1.0f; }},
        };
        // Photo
        Request req;
        req.dng_path = dir + "/input.dng";
        req.pack_dir = kPackDir;
        req.film = "warm400";
        req.output = "neutral";
        req.no_grain = true;
        req.keep_linear = true;
        req.has_settings = true;
        Result base;
        CHECK_MSG(dev.develop(req, base, err), err);
        for (const auto& [name, set] : cases) {
            Request r = req;
            set(r.settings);
            Result res;
            CHECK_MSG(dev.develop(r, res, err), err);
            const double d = mean_diff(base.linear, res.linear);
            std::printf("    Photo %-18s mean change %.5f\n", name, d);
            CHECK_MSG(d > 1e-4, std::string("Photo: ") + name + " has no effect");
        }
        // Darkroom
        DarkroomSession session(dev);
        CHECK_MSG(session.open(dir + "/input.dng", 800, Meter::Center, err), err);
        CHECK_MSG(session.set_look(kPackDir, "warm400", "neutral", 5500.0, {}, err), err);
        std::vector<float> a;
        std::vector<uint8_t> ra;
        const nlg::preview::FilmSettings d0 = session.defaults();
        CHECK_MSG(session.render(&d0, true, &a, ra, err), err);
        for (const auto& [name, set] : cases) {
            nlg::preview::FilmSettings s = d0;
            set(s);
            std::vector<float> b;
            std::vector<uint8_t> rb;
            CHECK_MSG(session.render(&s, true, &b, rb, err), err);
            const double d = mean_diff(a, b);
            std::printf("    Darkroom %-18s mean change %.5f\n", name, d);
            CHECK_MSG(d > 1e-4, std::string("Darkroom: ") + name + " has no effect");
        }
    }
    nlg::vk::destroy_context(ctx);
}

// Multiple exposure: a second call of add_exposures replaces the partial exposures instead of adding them to the old
// ones (audit 2026-11-26)
TEST(darkroom_add_exposures_replaces) {
    const std::string dng = kRawDir + "/emulator/input.dng";
    if (!std::ifstream(kPackDir + "/index.json")) SKIP("pack is missing");
    if (!std::ifstream(dng)) SKIP_OPTIONAL(kNoEmulatorCapture);
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err), err);
    {
        Developer dev;
        dev.use_context(&ctx);
        DarkroomSession session(dev);
        CHECK_MSG(session.open(dng, 400, Meter::Center, err), err);
        CHECK_MSG(session.set_look(kPackDir, "warm400", "neutral", 5500.0, {}, err), err);
        auto render = [&](const std::vector<std::string>& extra) {
            std::vector<float> lin;
            std::vector<uint8_t> rgba;
            CHECK_MSG(session.add_exposures(extra, Meter::Center, err), err);
            CHECK_MSG(session.render(nullptr, true, &lin, rgba, err), err);
            return lin;
        };
        const std::vector<float> one = render({dng});
        const std::vector<float> again = render({dng});
        const std::vector<float> two = render({dng, dng});
        CHECK(!one.empty() && one == again);  // formerly like two partial exposures
        CHECK(one != two);                    // the number of partial exposures has an effect
    }
    nlg::vk::destroy_context(ctx);
}

// A failed add_exposures keeps the previous partial exposures (formerly a partial list and an emptied renderer)
TEST(darkroom_add_exposures_keeps_on_error) {
    const std::string dng = kRawDir + "/emulator/input.dng";
    if (!std::ifstream(kPackDir + "/index.json")) SKIP("pack is missing");
    if (!std::ifstream(dng)) SKIP_OPTIONAL(kNoEmulatorCapture);
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err), err);
    {
        Developer dev;
        dev.use_context(&ctx);
        DarkroomSession session(dev);
        CHECK_MSG(session.open(dng, 400, Meter::Center, err), err);
        CHECK_MSG(session.set_look(kPackDir, "warm400", "neutral", 5500.0, {}, err), err);
        auto render = [&] {
            std::vector<float> lin;
            std::vector<uint8_t> rgba;
            CHECK_MSG(session.render(nullptr, true, &lin, rgba, err), err);
            return lin;
        };
        CHECK_MSG(session.add_exposures({dng, dng}, Meter::Center, err), err);
        const std::vector<float> two = render();
        err.clear();
        CHECK(!session.add_exposures({dng, kRawDir + "/missing.dng"}, Meter::Center, err) && !err.empty());
        const std::vector<float> after = render();
        CHECK(!two.empty() && two == after);
    }
    nlg::vk::destroy_context(ctx);
}

// Grain off (no_grain) sets the control grain.strength via set_module_param instead of a field access (Plan 4a,
// task 9): development and darkroom with no_grain yield the same image as with grain.strength = 0 in the
// controls, and the grain acts otherwise (image without no_grain with grain differs). Synthetic capture rggb_d65.
TEST(darkroom_no_grain_by_name) {
    nlg::preview::FilmSettings probe;
    CHECK(nlg::preview::set_module_param(probe, "grain.strength", 0.0f));  // name also applies without test data
    const std::string dng = kRawDir + "/rggb_d65/input.dng";
    if (!std::ifstream(dng) || !std::ifstream(kPackDir + "/index.json")) {
        ::nlg::test::skip("test capture or pack is missing");
        return;
    }
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err), err);
    {
        Developer dev;
        dev.use_context(&ctx);
        DarkroomSession session(dev);
        CHECK_MSG(session.open(dng, 400, Meter::Center, err), err);
        CHECK_MSG(session.set_look(kPackDir, "warm400", "neutral", 5500.0, {}, err), err);
        nlg::preview::FilmSettings d = session.defaults();
        d.grain = 0.5f;  // surely with grain
        nlg::preview::FilmSettings zero = d;
        CHECK(nlg::preview::set_module_param(zero, "grain.strength", 0.0f));
        CHECK(zero.grain == 0.0f);
        auto render = [&](const nlg::preview::FilmSettings& s, bool no_grain) {
            std::vector<float> lin;
            std::vector<uint8_t> rgba;
            CHECK_MSG(session.render(&s, no_grain, &lin, rgba, err), err);
            return lin;
        };
        const std::vector<float> no_grain = render(d, true);
        CHECK(!no_grain.empty() && no_grain == render(zero, false));
        CHECK(no_grain != render(d, false));
        // Development per job
        Request req;
        req.dng_path = dng;
        req.pack_dir = kPackDir;
        req.film = "warm400";
        req.output = "neutral";
        req.keep_linear = true;
        req.has_settings = true;
        req.settings = d;
        req.no_grain = true;
        Result a, b, c;
        CHECK_MSG(dev.develop(req, a, err), err);
        req.settings = zero;
        req.no_grain = false;
        CHECK_MSG(dev.develop(req, b, err), err);
        CHECK(!a.linear.empty() && a.linear == b.linear);
        req.settings = d;
        CHECK_MSG(dev.develop(req, c, err), err);
        CHECK(c.linear != a.linear);  // grain acts without no_grain
    }
    nlg::vk::destroy_context(ctx);
}

// Copy of a little-endian DNG with exposure time (1/den s) and ISO 100 in IFD0, written as a new IFD at the end
static bool with_exposure(const std::string& from, const std::string& to, uint32_t den) {
    std::ifstream in(from, std::ios::binary);
    std::vector<uint8_t> b{std::istreambuf_iterator<char>(in), std::istreambuf_iterator<char>()};
    if (b.size() < 8 || b[0] != 'I') return false;
    auto u32 = [](uint32_t v) { return std::array<uint8_t, 4>{uint8_t(v), uint8_t(v >> 8), uint8_t(v >> 16), uint8_t(v >> 24)}; };
    const size_t ifd = b[4] | b[5] << 8 | b[6] << 16 | size_t(b[7]) << 24;
    const int n = b[ifd] | b[ifd + 1] << 8;
    std::vector<std::array<uint8_t, 12>> e(static_cast<size_t>(n));
    std::memcpy(e.data(), &b[ifd + 2], e.size() * 12);
    if (b.size() % 2) b.push_back(0);
    const auto at = u32(uint32_t(b.size()));
    for (uint32_t v : {1u, den})
        for (uint8_t x : u32(v)) b.push_back(x);
    e.push_back({0x9A, 0x82, 5, 0, 1, 0, 0, 0, at[0], at[1], at[2], at[3]});  // 33434
    e.push_back({0x27, 0x88, 3, 0, 1, 0, 0, 0, 100, 0, 0, 0});                // 34855
    std::sort(e.begin(), e.end(), [](const auto& x, const auto& y) { return (x[0] | x[1] << 8) < (y[0] | y[1] << 8); });
    const auto start = u32(uint32_t(b.size()));
    std::copy(start.begin(), start.end(), b.begin() + 4);
    b.push_back(uint8_t(e.size())), b.push_back(uint8_t(e.size() >> 8));
    for (const auto& x : e) b.insert(b.end(), x.begin(), x.end());
    b.insert(b.end(), 4, 0);
    std::ofstream out(to, std::ios::binary);
    out.write(reinterpret_cast<const char*>(b.data()), std::streamsize(b.size()));
    return bool(out);
}

// Frame sequence (docs/50 #41 to #45) with a burst of the same capture: the shutter (kind 0) gives the image without a burst.
// The darkroom folds again when the controls change and after a new look. A frame with twice the exposure of the main
// frame (time × ISO) is scaled to half. Development and darkroom agree that the fold acts.
TEST(darkroom_sequence_folds_again) {
    const std::string dng = kRawDir + "/rggb_d65/input.dng";
    if (!std::ifstream(dng) || !std::ifstream(kPackDir + "/index.json")) {
        ::nlg::test::skip("test capture or pack is missing");
        return;
    }
    const std::string main = "/data/local/tmp/nlg_seq_main.dng", twice = "/data/local/tmp/nlg_seq_twice.dng";
    CHECK(with_exposure(dng, main, 100) && with_exposure(dng, twice, 50));
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err), err);
    {
        Developer dev;
        dev.use_context(&ctx);
        DarkroomSession session(dev);
        CHECK_MSG(session.open(main, 400, Meter::Center, err), err);
        CHECK_MSG(session.set_look(kPackDir, "warm400", "neutral", 5500.0, {}, err), err);
        const nlg::preview::FilmSettings off = session.defaults();
        auto with = [&](float kind) {
            nlg::preview::FilmSettings s = off;
            CHECK(nlg::preview::set_module_param(s, "sequence.interval_s", 0.1f) &&
                  nlg::preview::set_module_param(s, "sequence.kind", kind));
            return s;
        };
        auto render = [&](const nlg::preview::FilmSettings& s) {
            std::vector<float> lin;
            std::vector<uint8_t> rgba;
            CHECK_MSG(session.render(&s, true, &lin, rgba, err), err);
            return lin;
        };
        auto worst = [](const std::vector<float>& a, const std::vector<float>& b) {
            double d = !a.empty() && a.size() == b.size() ? 0.0 : 1e9;
            for (size_t i = 0; i < a.size() && i < b.size(); ++i) d = std::max(d, std::fabs(double(a[i]) - b[i]));
            return d;
        };
        const std::vector<float> plain = render(off);
        CHECK_MSG(session.add_exposures({main, main, main}, Meter::Center, err), err);
        CHECK(render(off) == plain);                      // off: the burst has no effect
        const double still = worst(render(with(0.0f)), plain);
        std::printf("    still burst against one frame %.2e\n", still);
        CHECK(still < 5e-3);
        const std::vector<float> grid = render(with(3.0f));  // only the controls changed
        CHECK(worst(grid, plain) > 0.05);
        CHECK(render(off) == plain);
        CHECK(render(with(3.0f)) == grid);
        CHECK_MSG(session.set_look(kPackDir, "warm400", "neutral", 5500.0, {}, err), err);
        CHECK(render(with(3.0f)) == grid);                // new look: new pass, the fold is there again
        CHECK_MSG(session.add_exposures({twice, twice, twice}, Meter::Center, err), err);
        const std::vector<float> drift = render(with(0.0f));
        CHECK(worst(drift, plain) > 0.02);                // same raw values at twice the exposure: half the light
        // Photo booth in the format of the strip (PhotoFrame.STRIP): the crop is the strip, exposed except for the gaps
        CHECK(session.set_format(3.236, 36.0) && !session.set_format(3.236, 36.0));
        CHECK_MSG(session.set_look(kPackDir, "warm400", "neutral", 5500.0, {}, err), err);
        const std::vector<float> strip = render(with(4.0f));
        const int w = session.width(), h = session.height(), lng = std::max(w, h), sht = std::min(w, h);
        CHECK(std::abs(double(lng) / sht - 3.236) < 0.03 && strip.size() == size_t(w) * h * 3);
        CHECK(session.set_format(0.0, 36.0));             // back to the chosen format: the image as before
        CHECK_MSG(session.set_look(kPackDir, "warm400", "neutral", 5500.0, {}, err), err);
        CHECK(render(off) == plain);
        // Development per job
        auto develop = [&](const nlg::preview::FilmSettings& s, const std::vector<std::string>& extra) {
            Request req;
            req.dng_path = main;
            req.pack_dir = kPackDir;
            req.film = "warm400";
            req.output = "neutral";
            req.keep_linear = true;
            req.no_grain = true;
            req.has_settings = true;
            req.settings = s;
            req.exposures = extra;
            Result r;
            CHECK_MSG(dev.develop(req, r, err), err);
            return r.linear;
        };
        const std::vector<float> one = develop(off, {});
        CHECK(develop(off, {main, main, main}) == one);
        CHECK(worst(develop(with(0.0f), {main, main, main}), one) < 5e-3);
        CHECK(worst(develop(with(0.0f), {twice, twice, twice}), one) > 0.02);
        CHECK(worst(develop(with(4.0f), {main, main, main}), one) > 0.05);
    }
    nlg::vk::destroy_context(ctx);
    std::remove(main.c_str());
    std::remove(twice.c_str());
}

// Multiple exposure in the darkroom via named inputs (Plan 4a, task 9): look with the variant doppel,
// the same capture as a further exposure. Weighting (ev_last/ev_others) and position (matrix/shift) act, a
// repeated set_look with the same look restores the remembered inputs (same image). Without a further exposure
// the weighting applies after a new look just as before (apply_inputs in set_look).
TEST(darkroom_multi_exposure_inputs_by_name) {
    const std::string dng = kRawDir + "/rggb_d65/input.dng";
    if (!std::ifstream(dng) || !std::ifstream(kPackDir + "/index.json")) {
        ::nlg::test::skip("test capture or pack is missing");
        return;
    }
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err), err);
    {
        Developer dev;
        dev.use_context(&ctx);
        nlg::preview::BakeOptions doppel;
        doppel.modules = {"doppel"};
        const float nan = std::numeric_limits<float>::quiet_NaN();
        auto set = [](DarkroomSession& s, const char* input, std::vector<float> v) {
            return s.set_module_inputs("multi_exposure", input, v.data(), int(v.size()));
        };
        auto render = [&](DarkroomSession& s) {
            std::vector<float> lin;
            std::vector<uint8_t> rgba;
            CHECK_MSG(s.render(nullptr, true, &lin, rgba, err), err);
            return lin;
        };
        DarkroomSession session(dev);
        CHECK_MSG(session.open(dng, 400, Meter::Center, err), err);
        CHECK_MSG(session.set_look(kPackDir, "warm400", "neutral", 5500.0, doppel, err), err);
        CHECK_MSG(session.add_exposures({dng}, Meter::Center, err), err);
        CHECK(!set(session, "nope", {0.0f}));                 // unknown input
        CHECK(!set(session, "matrix", {1.0f, 0.0f, 0.0f}));  // wrong length
        const std::vector<float> plain = render(session);    // defaults: evEach, no position
        CHECK(set(session, "ev_last", {nan}) && set(session, "ev_others", {nan}));
        CHECK(render(session) == plain);  // NaN = evEach
        CHECK(set(session, "ev_last", {0.0f}) && set(session, "ev_others", {-1.0f}));
        const std::vector<float> weighted = render(session);
        CHECK(!plain.empty() && weighted != plain);  // weighting acts
        CHECK(set(session, "matrix", {1.0f, 0.0f, 0.0f, 1.0f}) && set(session, "shift", {0.1f, 0.0f}));
        const std::vector<float> posed = render(session);
        CHECK(posed != weighted);  // position acts
        CHECK_MSG(session.set_look(kPackDir, "warm400", "neutral", 5500.0, doppel, err), err);
        CHECK(render(session) == posed);  // replay of the remembered inputs in the new look

        // Without a further exposure: weighting applies immediately and equally after a new look
        DarkroomSession single(dev);
        CHECK_MSG(single.open(dng, 400, Meter::Center, err), err);
        CHECK_MSG(single.set_look(kPackDir, "warm400", "neutral", 5500.0, doppel, err), err);
        const std::vector<float> single_plain = render(single);
        CHECK(set(single, "ev_last", {0.0f}) && set(single, "ev_others", {-1.0f}));
        const std::vector<float> single_weighted = render(single);
        CHECK(single_weighted != single_plain);  // ev_last instead of evEach (−1)
        CHECK_MSG(single.set_look(kPackDir, "warm400", "neutral", 5500.0, doppel, err), err);
        CHECK(render(single) == single_weighted);
    }
    nlg::vk::destroy_context(ctx);
}

// Development per job with position (multiTransform, Request.bake.multi_xform): matrix, shift and size by name.
// Identity with offset yields a different image than pure identity;
// pure identity equals the job without position.
TEST(develop_multi_transform_by_name) {
    const std::string dng = kRawDir + "/rggb_d65/input.dng";
    if (!std::ifstream(dng) || !std::ifstream(kPackDir + "/index.json")) {
        ::nlg::test::skip("test capture or pack is missing");
        return;
    }
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err), err);
    {
        Developer dev;
        dev.use_context(&ctx);
        Request req;
        req.dng_path = dng;
        req.pack_dir = kPackDir;
        req.film = "warm400";
        req.output = "neutral";
        req.keep_linear = true;
        req.no_grain = true;
        req.bake.modules = {"doppel"};
        req.exposures = {dng};
        Result none, identity, shifted;
        CHECK_MSG(dev.develop(req, none, err), err);
        req.bake.multi_xform = true;  // multi_m identity, multi_t 0
        CHECK_MSG(dev.develop(req, identity, err), err);
        req.bake.multi_t[0] = 0.1;
        CHECK_MSG(dev.develop(req, shifted, err), err);
        CHECK(!none.linear.empty() && identity.linear == none.linear);
        CHECK(shifted.linear != identity.linear);
    }
    nlg::vk::destroy_context(ctx);
}

namespace {

// Peak of main memory (VmHWM) in MB; clear_refs "5" resets it to the current state.
double peak_mb() {
    std::ifstream f("/proc/self/status");
    std::string line;
    while (std::getline(f, line))
        if (line.rfind("VmHWM:", 0) == 0) return std::stod(line.substr(6)) / 1024.0;
    return 0.0;
}

double rss_mb() {
    std::ifstream f("/proc/self/status");
    std::string line;
    while (std::getline(f, line))
        if (line.rfind("VmRSS:", 0) == 0) return std::stod(line.substr(6)) / 1024.0;
    return 0.0;
}

}  // namespace

// Memory of the development at 12 MP (docs/12 M3): fp16 input, scene free after the upload, result directly 8 bit.
// The main memory of the process is measured (on the emulator device memory lies in the host and does not count).
TEST(develop_memory_12mp) {
    const std::string dng = kRawDir + "/large_12mp/input.dng";
    if (!std::ifstream(dng) || !std::ifstream(kPackDir + "/index.json")) {
        ::nlg::test::skip("large capture or pack is missing");
        return;
    }
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err), err);
    {
        Developer dev;
        dev.use_context(&ctx);
        Request req;
        req.dng_path = dng;
        req.pack_dir = kPackDir;
        req.film = "warm400";
        req.output = "neutral";
        Result warm;  // create pack and pipelines once so that only the image buffers are measured
        req.dng_path = kRawDir + "/rggb_d65/input.dng";
        CHECK_MSG(dev.develop(req, warm, err), err);
        warm = Result{};
        req.dng_path = dng;
        {  // raw stage alone
            std::ofstream("/proc/self/clear_refs") << "5";
            const double b0 = rss_mb();
            RawImage raw;
            CHECK_MSG(read_dng(dng, raw, err), err);
            const double after_read = peak_mb() - b0;
            Scene scene;
            CHECK_MSG(develop_scene(raw, Meter::Center, scene, err), err);
            std::printf("    Raw stage: read %.0f MB, with demosaicing and XYZ %.0f MB\n", after_read, peak_mb() - b0);
            const RawTimings& tm = last_raw_timings();
            std::printf("    Raw split: read %.0f, demosaicing %.0f, highlights %.0f, denoising %.0f, "
                        "opcodes %.0f, XYZ and metering %.0f ms\n",
                        tm.read, tm.demosaic, tm.highlights, tm.denoise, tm.opcodes, tm.xyz);
            std::printf("    XYZ split: preview image %.0f, low light %.0f, hue %.0f, matrix %.0f, "
                        "metering %.0f, scaling %.0f ms\n",
                        tm.xyz_shrink, tm.xyz_low_light, tm.xyz_hue, tm.xyz_matrix, tm.xyz_meter, tm.xyz_scale);
            const DenoiseTimings& dt = last_denoise_timings();
            std::printf("    Denoising split: prepare %.0f, forward %.0f, Y %.0f, C1 %.0f, C2 %.0f, "
                        "inverse %.0f ms\n",
                        dt.setup, dt.forward, dt.plane[0], dt.plane[1], dt.plane[2], dt.inverse);
            std::printf("    Planes split: smoothing %.0f, noise measure %.0f, thresholds %.0f, "
                        "brightness from step 1 %.0f ms\n",
                        dt.smooth, dt.measure, dt.threshold, dt.fused);
        }
        std::ofstream("/proc/self/clear_refs") << "5";
        const double base = rss_mb();
        Result res;
        CHECK_MSG(dev.develop(req, res, err), err);
        const double peak = peak_mb() - base;
        const double mp = double(res.width) * res.height / 1e6;
        std::printf("    %d×%d (%.1f MP): peak %.0f MB above the starting state = %.1f bytes/pixel "
                    "(RAW %.0f ms, bake %.0f ms, film %.0f ms)\n",
                    res.width, res.height, mp, peak, peak * 1024.0 * 1024.0 / (mp * 1e6), res.raw_ms, res.bake_ms,
                    res.render_ms);
        std::printf("    Film split: upload %.0f ms, GPU with readback %.0f ms, "
                    "rest (creation, encoding) %.0f ms\n",
                    res.upload_ms, res.gpu_ms, res.render_ms - res.upload_ms - res.gpu_ms);
        CHECK(res.linear.empty() && res.rgba.size() == size_t(res.width) * res.height * 4);
        CHECK_MSG(peak * 1024.0 * 1024.0 / (mp * 1e6) <= 26.0, "Memory per pixel");
        // Strips of another height: same image, less memory for target and adjacency effects
        std::ofstream("/proc/self/clear_refs") << "5";
        const double base2 = rss_mb();
        Request tiled_req = req;
        tiled_req.tile_rows = 750;
        Result tiled;
        CHECK_MSG(dev.develop(tiled_req, tiled, err), err);
        const double peak2 = peak_mb() - base2;
        std::printf("    in %d strips: peak %.0f MB = %.1f bytes/pixel (Film %.0f ms)\n", tiled.tiles, peak2,
                    peak2 * 1024.0 * 1024.0 / (mp * 1e6), tiled.render_ms);
        CHECK(tiled.tiles >= 4);
        CHECK_MSG(tiled.rgba == res.rgba, "strips yield a different image");
        // Small strips as with a running viewfinder (docs/38 §13): also the same image
        Request small_req = req;
        small_req.tile_rows = 64;
        Result small;
        CHECK_MSG(dev.develop(small_req, small, err), err);
        CHECK(small.tiles > tiled.tiles);
        CHECK_MSG(small.rgba == res.rgba, "small strips yield a different image");
        // With a running viewfinder (docs/38 §13): smaller strips, light sources/halation in partial jobs, yielding to the
        // viewfinder in between – the same image
        std::atomic<bool> stop{false};
        std::thread fake_viewfinder([&] {
            while (!stop) {
                nlg::activity::viewfinder_presented();
                std::this_thread::sleep_for(std::chrono::milliseconds(33));
            }
        });
        Result with_vf;
        const bool ok_vf = dev.develop(req, with_vf, err);
        // Second photo: strip and band size follow the GPU time of the first (docs/38 §13, round 7),
        // the image stays the same
        Result with_vf2;
        const bool ok_vf2 = ok_vf && dev.develop(req, with_vf2, err);
        stop = true;
        fake_viewfinder.join();
        CHECK_MSG(ok_vf && ok_vf2, err);
        // Small strips also without a viewfinder (it may start during the photo), so not fewer with it
        CHECK(res.tiles > tiled.tiles && with_vf.tiles >= res.tiles);
        CHECK_MSG(with_vf.rgba == res.rgba, "a different image with a running viewfinder");
        std::printf("    with viewfinder: %d strips, then adjusted %d strips (Film %.0f / %.0f ms)\n", with_vf.tiles,
                    with_vf2.tiles, with_vf.render_ms, with_vf2.render_ms);
        CHECK_MSG(with_vf2.rgba == res.rgba, "a different image with adjusted strip size");
        // File output paths of the app (docs/49 DEV-16): JPEG with a size setting (resize) and TIFF 16, bytes per pixel
        // of the capture
        auto file_peak = [&](OutputFormat format, double megapixels, const char* label) {
            Request file_req = req;
            file_req.file.format = format;
            file_req.file.megapixels = megapixels;
            std::ofstream("/proc/self/clear_refs") << "5";
            const double b = rss_mb();
            Result r;
            CHECK_MSG(dev.develop(file_req, r, err), err);
            const double bpp = (peak_mb() - b) * 1024.0 * 1024.0 / (mp * 1e6);
            std::printf("    %s: %d×%d, peak %.1f bytes/pixel\n", label, r.width, r.height, bpp);
            CHECK(!r.encoded.empty());
            return bpp;
        };
        CHECK_MSG(file_peak(OutputFormat::Jpeg, 8.0, "JPEG 8 MP") <= 26.0, "Memory per pixel, JPEG with resize");
        CHECK_MSG(file_peak(OutputFormat::Tiff16, 0.0, "TIFF 16") <= 26.0, "Memory per pixel, TIFF 16");
    }
    nlg::vk::destroy_context(ctx);
}
