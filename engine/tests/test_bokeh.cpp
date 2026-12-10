// Bokeh from the depth map (docs/35 K6): engine against the lab model (lab/tools/make_bokeh_ref.py) and properties.
#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <fstream>
#include <thread>

#include "color_util.h"
#include "develop/bokeh.h"
#include "film/pack.h"  // float_to_half
#include "film/view_bokeh.h"
#include "util/activity.h"
#include "vk/context.h"
#include "nlg_test.h"
#include "util/json.h"

using namespace nlg::develop;

namespace {

const std::string kRefDir = "/data/local/tmp/nlg_data/bokeh_ref";

// Reads a float file; it must contain exactly n values
bool read_floats(const std::string& path, size_t n, std::vector<float>& out) {
    return nlg::test::read_floats(path, out) && out.size() == n;
}

}  // namespace

TEST(bokeh_matches_lab) {
    if (!std::ifstream(kRefDir + "/meta.json")) {
        ::nlg::test::skip(kRefDir + " is missing");
        return;
    }
    nlg::json::Value meta;
    std::string err;
    CHECK_MSG(nlg::test::read_json(kRefDir + "/meta.json", meta, err), err);
    const int w = int(meta["width"].num()), h = int(meta["height"].num());
    const float um = float(meta["umPerPx"].num());
    std::vector<float> scene;
    CHECK(read_floats(kRefDir + "/scene.bin", size_t(w) * h * 3, scene));
    nlg::vk::Context ctx;
    CHECK_MSG(nlg::vk::create_context(ctx, err), err);
    for (const auto& [name, c] : meta["cases"].object) {
        BokehOptions o;
        o.on = true;
        o.depth_path = kRefDir + "/depth.depth";
        o.f_number = float(c["fNumber"].num());
        o.focal_mm = float(c["focalMm"].num());
        o.near_m = float(c["nearM"].num());
        o.focus_x = float(c["focusX"].num());
        o.focus_y = float(c["focusY"].num());
        o.blades = int(c["blades"].num());
        o.roundness = float(c["roundness"].num());
        o.rotation_deg = float(c["rotationDeg"].num());
        o.ring = float(c["ring"].num());
        o.soft = float(c["soft"].num());
        o.spherical = float(c["spherical"].num());
        o.lca_um = float(c["lcaUm"].num());
        // Lenses of wave 3 (docs/42)
        o.blade_curvature = float(c["bladeCurvature"].num(0.0));
        o.squeeze = float(c["squeeze"].num(1.0));
        o.apodization = float(c["apodization"].num(0.0));
        o.onion_amount = float(c["onionAmount"].num(0.0));
        o.onion_rings = float(c["onionRings"].num(8.0));
        CHECK_MSG(bokeh_mask_from_name(c["mask"].str().empty() ? "disc" : c["mask"].str(), o.mask), name);
        o.mask_a = float(c["maskA"].num(0.0));
        o.mask_b = float(c["maskB"].num(0.0));
        o.mask_angle_deg = float(c["maskAngleDeg"].num(0.0));
        o.split_diopter = float(c["splitDiopter"].num(0.0));
        o.split_angle_deg = float(c["splitAngleDeg"].num(180.0));
        o.split_pos = float(c["splitPos"].num(0.0));
        o.split_width = float(c["splitWidth"].num(0.15));
        o.max_kernel_px = int(c["maxKernelPx"].num(8.0));
        // Lenses of wave 4 (docs/43)
        o.blade_skew = float(c["bladeSkew"].num(0.0));
        o.ring_power = float(c["ringPower"].num(6.0));
        o.core_amount = float(c["coreAmount"].num(0.0));
        o.skew = float(c["skew"].num(0.0));
        o.skew_angle_deg = float(c["skewAngleDeg"].num(0.0));
        o.spherical_chroma = float(c["sphericalChroma"].num(0.0));
        o.split_band = float(c["splitBand"].num(0.0));
        o.mask_c = float(c["maskC"].num(0.0));
        // Cat's eye, swirl and field curvature were removed from the repository on 2026-11-29 (AGENTS.md) and
        // do not come back: no reference case may use them.
        for (const char* key : {"catEye", "swirl", "fieldCurvatureUm", "fieldCurvature4Um"})
            CHECK_MSG(c[key].num(0.0) == 0.0, name + ": reference case uses " + key + ", which the engine does not compute");
        std::vector<float> want;
        CHECK(read_floats(kRefDir + "/" + name + ".bin", scene.size(), want));
      for (const nlg::vk::Context* use : {static_cast<const nlg::vk::Context*>(nullptr), static_cast<const nlg::vk::Context*>(&ctx)}) {
        std::vector<float> got = scene;
        const auto t0 = std::chrono::steady_clock::now();
        bool used_gpu = false;
        CHECK_MSG(apply_bokeh(got, w, h, 1, um, o, err, use, &used_gpu), err);
        // apply_bokeh falls back to the CPU on a GPU error: the GPU pass must really have run
        CHECK_MSG(used_gpu == (use != nullptr), name + ": GPU path not used");
        const double ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
        // Deviation relative to the brightness (highlights are bright, background dark)
        double worst = 0.0, sum = 0.0;
        for (size_t i = 0; i < got.size(); ++i) {
            const double d = std::fabs(double(got[i]) - want[i]) / (std::fabs(double(want[i])) + 0.02);
            worst = std::max(worst, d);
            sum += d;
        }
        std::printf("    %-14s %s mean deviation %.4f, highest %.3f (%.0f ms)\n", name.c_str(), use ? "GPU" : "CPU",
                    sum / double(got.size()), worst, ms);
        CHECK_MSG(sum / double(got.size()) < 0.01 && worst < 0.1, name);
      }
    }
    nlg::vk::destroy_context(ctx);
}

// Viewfinder running (docs/38 §13): the GPU bokeh batches short dispatches and splits long ones into bands (jobs
// with priority for the viewfinder in between). The image must be bit-identical to the one without bands.
TEST(bokeh_gpu_bands_with_viewfinder_equal_whole) {
    const int w = 1200, h = 900;
    std::vector<float> scene(size_t(w) * h * 3);
    for (int y = 0; y < h; ++y)
        for (int x = 0; x < w; ++x)
            for (int c = 0; c < 3; ++c)  // highlights on a grid, so the discs are visible
                scene[(size_t(y) * w + x) * 3 + c] = ((x / 37 + y / 29) % 7 == 0 ? 4.0f : 0.1f) + 0.05f * float(c);
    // Depth: near at the left, far at the right, a strong blur over several layers
    const std::string depth = "/data/local/tmp/nlg_data/bokeh_bands.depth";
    {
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
    std::vector<float> whole = scene, banded = scene;
    bool gpu = false;
    CHECK_MSG(apply_bokeh(whole, w, h, 1, 4.0f, o, err, &ctx, &gpu), err);
    CHECK_MSG(gpu, "GPU path not used");
    std::atomic<bool> stop{false};
    std::thread fake_viewfinder([&] {
        while (!stop) {
            nlg::activity::viewfinder_presented();
            std::this_thread::sleep_for(std::chrono::milliseconds(33));
        }
    });
    const bool ok = apply_bokeh(banded, w, h, 1, 4.0f, o, err, &ctx, &gpu);
    stop = true;
    fake_viewfinder.join();
    CHECK_MSG(ok && gpu, err);
    CHECK_MSG(banded == whole, "bands with a running viewfinder yield a different image");
    CHECK_MSG(banded != scene, "no blur at all: the test does not cover the layers");
    // Viewfinder that starts during the bokeh (docs/49 DEV-09): the bokeh switches to bands, same image
    for (int i = 0; i < 200 && nlg::activity::viewfinder_active(); ++i)
        std::this_thread::sleep_for(std::chrono::milliseconds(10));
    CHECK(!nlg::activity::viewfinder_active());
    std::vector<float> late = scene;
    stop = false;
    std::thread late_viewfinder([&] {
        std::this_thread::sleep_for(std::chrono::milliseconds(5));
        while (!stop) {
            nlg::activity::viewfinder_presented();
            std::this_thread::sleep_for(std::chrono::milliseconds(33));
        }
    });
    const bool ok_late = apply_bokeh(late, w, h, 1, 4.0f, o, err, &ctx, &gpu);
    stop = true;
    late_viewfinder.join();
    CHECK_MSG(ok_late && gpu, err);
    CHECK_MSG(late == whole, "a viewfinder that starts during the bokeh yields a different image");
    nlg::vk::destroy_context(ctx);
}

TEST(bokeh_kernel_is_normalised_and_round) {
    BokehOptions o;
    int size = 0;
    const std::vector<float> k = bokeh_kernel(6.0f, o, size);
    double total = 0.0;
    for (float v : k) total += v;
    CHECK(std::fabs(total - 1.0) < 1e-4);
    const int c = size / 2;
    CHECK(std::fabs(k[size_t(c) * size + c + 4] - k[size_t(c + 4) * size + c]) < 1e-6f);  // rund
    CHECK(k[size_t(c) * size + c + size / 2] == 0.0f);  // outside the disc
}

// Every built-in lens (core/media Bokeh.kt, the values that shape the kernel): the kernel sums to 1 also for small blur
// circles. Thin pupils (slit, mesh, spokes) are missed by all sub-samples there; then the kernel is the identity
// instead of empty (empty = the layer loses colour and coverage: black band near the focal plane).
TEST(bokeh_kernel_sums_to_one_for_all_lenses) {
    const char* const lenses[] = {
        R"({"blades": 9, "roundness": 0.85, "spherical": -0.25})",                              // klar, bifo, fascia
        R"({"spherical": 0.8})",                                                                // seifenblase
        R"({"soft": 0.2, "spherical": -0.6})",                                                  // weich
        R"({"blades": 5, "ring": 0.15})",                                                       // penta
        R"({"blades": 11, "roundness": 0.9, "soft": 0.1, "spherical": -0.45})",                 // sonor
        R"({"apodization": 0.5})",                                                              // satin
        R"({"soft": 0.15, "mask": "sieve", "maskA": 16, "maskB": 0.45})",                       // velum
        R"({"soft": 0.5, "spherical": -0.9})",                                                  // monokel
        R"({"mask": "annulus", "maskA": 0.4})",                                                 // anulus
        R"({"spherical": -0.15, "squeeze": 1.5})",                                              // ovalis
        R"({"blades": 6, "spherical": -0.2, "bladeCurvature": -0.45})",                         // stella
        R"({"ring": 0.25, "onionAmount": 0.25, "onionRings": 8})",                              // asphera
        R"({"mask": "twin", "maskA": 0.32, "maskB": 0.62})",                                    // gemini
        R"({"mask": "slit", "maskA": 0.14})",                                                   // rima
        R"({"mask": "crescent", "maskA": 0.45, "maskB": 0.85})",                                // luna
        R"({"mask": "chroma"})",                                                                // chroma
        R"({"mask": "mesh", "maskA": 5, "maskB": 0.28})",                                       // reticula
        R"({"blades": 6, "ring": 0.12, "spherical": -0.1})",                                    // favus
        R"({"blades": 7, "roundness": 0.5, "soft": 0.05, "spherical": -0.3})",                  // septima
        R"({"blades": 3, "roundness": 0.15, "ring": 0.1, "rotationDeg": -30})",                 // trigon
        R"({"blades": 4, "roundness": 0.1, "ring": 0.2, "soft": 0.05, "spherical": 0.2, "rotationDeg": 45})",  // rhombus
        R"({"blades": 6, "roundness": 0.3, "ring": 0.1, "spherical": -0.2, "bladeSkew": 0.28})",              // serra
        R"({"blades": 8, "roundness": 0.6, "ring": 0.05, "spherical": -0.1})",                  // purpura
        R"({"soft": 0.2, "spherical": 0.35})",                                                  // vesper
        R"({"blades": 7, "roundness": 0.4, "ring": 0.3, "spherical": 0.15, "onionAmount": 0.12, "onionRings": 6})",  // mobilis
        R"({"ring": 0.15, "spherical": -0.15, "sphericalChroma": 0.4})",                        // tinctura
        R"({"soft": 0.35, "spherical": -0.3, "coreAmount": 3})",                                // nimbus
        R"({"ring": 0.75, "spherical": 0.2, "ringPower": 14})",                                 // bulla
        R"({"blades": 6, "roundness": 0.6, "ring": 0.55})",                                     // duplex
        R"({"ring": 0.45, "coreAmount": 2.5})",                                                 // ocellus
        R"({"soft": 0.3, "onionAmount": 0.45, "onionRings": 3})",                               // orbis
        R"({"mask": "spider", "maskA": 0.35, "maskB": 4, "maskC": 0.1})",                       // aranea
        R"({"soft": 0.05, "spherical": -0.2, "squeeze": 2})",                                   // oblonga
        R"({"ring": 0.2, "onionAmount": 0.45, "onionRings": 10})",                              // zonula
        R"({"ring": 0.1, "spherical": -0.1, "skew": 0.85, "skewAngleDeg": 35})",                // devia
        R"({"blades": 3, "spherical": -0.1, "bladeCurvature": -0.6, "rotationDeg": -30})",      // tricorn
        R"({"blades": 5, "ring": 0.05, "spherical": -0.15, "bladeCurvature": -0.35, "bladeSkew": 0.3})",  // rotula
        R"({"mask": "trichroma", "maskA": 0.45, "maskB": 0.5})",                                // trichroma
        R"({"mask": "chromarings", "maskA": 0.58, "maskB": 0.82, "maskC": 0.1})",               // iris
        R"({"mask": "spiral", "maskA": 2.5, "maskB": 0.45, "maskC": 1})",                       // helix
        R"({"mask": "spiral", "maskA": 0.5, "maskB": 0.5, "maskC": 6})",                        // turbina
        R"({"mask": "checker", "maskA": 6})",                                                   // tessella
        R"({"mask": "rings", "maskA": 4, "maskB": 0.5})",                                       // cyclos
        R"({"mask": "spokes", "maskA": 0.13, "maskB": 2})",                                     // crux
        R"({"mask": "phyllo", "maskA": 21, "maskB": 0.1})",                                     // flora
        R"({"mask": "stripes", "maskA": 5, "maskB": 0.5, "maskC": 0.12})",                      // tigris
        R"({"mask": "carpet", "maskA": 3, "maskB": 0.9})",                                      // fractus
    };
    for (const char* json : lenses) {
        BokehOptions o;
        std::string err;
        CHECK_MSG(parse_bokeh_lens(json, o, err), err);
        for (int orientation : {1, 6})
            for (int step = 0; step <= 30; ++step)
                for (float sign : {-1.0f, 1.0f})
                    for (int ch = 0; ch < 3; ++ch) {
                        o.orientation = orientation;
                        const float r = sign * (0.5f + 0.05f * float(step));
                        int size = 0;
                        const std::vector<float> k = bokeh_kernel(r, o, size, ch);
                        double total = 0.0;
                        for (float v : k) total += v;
                        CHECK_MSG(size * size == int(k.size()) && std::fabs(total - 1.0) < 1e-4,
                                  std::string(json) + " r " + std::to_string(r) + " channel " + std::to_string(ch));
                    }
    }
}

TEST(bokeh_coc_follows_thin_lens) {
    // Half the f-number, double the circle of confusion; in front of and behind the focal plane with the opposite sign
    const float a = signed_coc_px(0.1f, 0.5f, 50.0f, 2.8f, 0.5f, 20.0f, 0.0f);
    const float b = signed_coc_px(0.1f, 0.5f, 50.0f, 5.6f, 0.5f, 20.0f, 0.0f);
    CHECK(std::fabs(a / b - 2.0f) < 1e-3f);
    CHECK(a < 0.0f && signed_coc_px(0.9f, 0.5f, 50.0f, 2.8f, 0.5f, 20.0f, 0.0f) > 0.0f);
    CHECK(std::fabs(signed_coc_px(0.5f, 0.5f, 50.0f, 2.8f, 0.5f, 20.0f, 0.0f)) < 1e-6f);
}


// --- Lenses of wave 3 (docs/42 §10) ------------------------------------------------------------------------

namespace {

// Number of rows or columns with content
void extent(const std::vector<float>& k, int size, int& width, int& height) {
    width = height = 0;
    for (int a = 0; a < size; ++a) {
        double col = 0.0, row = 0.0;
        for (int b = 0; b < size; ++b) {
            col += k[size_t(b) * size + a];
            row += k[size_t(a) * size + b];
        }
        width += col > 1e-6;
        height += row > 1e-6;
    }
}

// Centroid of the kernel relative to the center
void centroid(const std::vector<float>& k, int size, double& cx, double& cy) {
    cx = cy = 0.0;
    const int c = size / 2;
    for (int i = 0; i < size; ++i)
        for (int j = 0; j < size; ++j) {
            cx += double(k[size_t(i) * size + j]) * (j - c);
            cy += double(k[size_t(i) * size + j]) * (i - c);
        }
}

}  // namespace

// Ovalis: vertically oval disc, height divided by width = squeeze factor; in the rotated image (EXIF 6) it lies transverse
TEST(bokeh_squeeze_gives_axis_ratio) {
    BokehOptions o;
    o.squeeze = 1.5f;
    int size = 0, w = 0, h = 0;
    std::vector<float> k = bokeh_kernel(-15.0f, o, size);
    extent(k, size, w, h);
    CHECK(std::fabs(double(h) / w - 1.5) < 0.12);
    o.orientation = 6;
    k = bokeh_kernel(-15.0f, o, size);
    extent(k, size, w, h);
    CHECK(std::fabs(double(w) / h - 1.5) < 0.12);
}

// Anulus: ring instead of disc, inner radius = ε · outer radius
TEST(bokeh_annulus_inner_radius) {
    BokehOptions o;
    o.mask = BokehMask::Annulus;
    o.mask_a = 0.4f;
    int size = 0;
    const std::vector<float> k = bokeh_kernel(-15.0f, o, size);
    const int c = size / 2;
    CHECK(k[size_t(c) * size + c] == 0.0f && k[size_t(c) * size + c + 4] == 0.0f);
    float peak = 0.0f;
    for (int j = c; j < size; ++j) peak = std::max(peak, k[size_t(c) * size + j]);
    int inner = 0;
    while (k[size_t(c) * size + c + inner] <= 0.5f * peak) ++inner;
    CHECK(std::abs(inner - 6) <= 1);  // 0,4 · 15 px
}

// Luna: half moon; in front of the focal plane point-mirrored relative to behind. Chroma: the other half per channel.
TEST(bokeh_crescent_mirrors_in_front_and_chroma_splits_channels) {
    BokehOptions o;
    o.mask = BokehMask::Crescent;
    o.mask_a = 0.45f;
    o.mask_b = 0.85f;
    int size = 0, size2 = 0;
    const std::vector<float> back = bokeh_kernel(-12.0f, o, size), front = bokeh_kernel(12.0f, o, size2);
    CHECK(size == size2);
    double bx, by, fx, fy;
    centroid(back, size, bx, by);
    centroid(front, size, fx, fy);
    CHECK(bx < -2.0 && fx > 2.0);
    float worst = 0.0f;
    for (size_t i = 0; i < back.size(); ++i) worst = std::max(worst, std::fabs(front[i] - back[back.size() - 1 - i]));
    CHECK(worst < 1e-6f);

    BokehOptions c;
    c.mask = BokehMask::Chroma;
    const std::vector<float> red = bokeh_kernel(-12.0f, c, size, 0);
    const std::vector<float> green = bokeh_kernel(-12.0f, c, size, 1);
    const std::vector<float> blue = bokeh_kernel(-12.0f, c, size, 2);
    double rx, ry, gx, gy;
    centroid(red, size, rx, ry);
    centroid(green, size, gx, gy);
    CHECK(rx < -2.0 && gx > 2.0);
    CHECK(green == blue);
    double total = 0.0;
    for (float v : red) total += v;
    CHECK(std::fabs(total - 1.0) < 1e-4);  // normalized per channel: the focal plane stays color-neutral
}

// The shape stands upright in the photo: in the rotated image (EXIF 6, 3, 8) the kernel is the rotated upright kernel
TEST(bokeh_kernel_follows_orientation) {
    BokehOptions o;
    o.mask = BokehMask::Slit;
    o.mask_a = 0.14f;
    int size = 0, w = 0, h = 0;
    std::vector<float> k = bokeh_kernel(-14.0f, o, size);
    extent(k, size, w, h);
    CHECK(w > 3 * h);  // upright: horizontal stroke
    for (int orientation : {6, 8}) {
        o.orientation = orientation;
        k = bokeh_kernel(-14.0f, o, size);
        extent(k, size, w, h);
        CHECK(h > 3 * w);  // sensor rotated by 90°: vertical in the sensor image
    }
    // Crescent: centroid on the left in the upright image; with EXIF 6 the upright left is the bottom of the sensor image
    o.mask = BokehMask::Crescent;
    o.mask_a = 0.45f;
    o.mask_b = 0.85f;
    double cx, cy;
    o.orientation = 6;
    k = bokeh_kernel(-12.0f, o, size);
    centroid(k, size, cx, cy);
    CHECK(cy > 2.0 && std::fabs(cx) < 0.5);
    o.orientation = 3;
    k = bokeh_kernel(-12.0f, o, size);
    centroid(k, size, cx, cy);
    CHECK(cx > 2.0);
    float x = 0.25f, y = -0.5f;
    bokeh_upright(8, x, y);
    CHECK(x == -0.5f && y == -0.25f);
}

// All eight EXIF orientations: depth map (upright) and bokeh_upright hit the same pixel as the output
// (output.cpp source, expectation like encode_output_all_orientations)
TEST(bokeh_depth_follows_all_orientations) {
    const int w = 3, h = 2;  // scene in sensor orientation: a b c / d e f
    const std::vector<int> expected[9] = {
        {}, {0, 1, 2, 3, 4, 5}, {2, 1, 0, 5, 4, 3}, {5, 4, 3, 2, 1, 0}, {3, 4, 5, 0, 1, 2},
        {0, 3, 1, 4, 2, 5}, {3, 0, 4, 1, 5, 2}, {5, 2, 4, 1, 3, 0}, {2, 5, 1, 4, 0, 3}};
    for (int o = 1; o <= 8; ++o) {
        const int uw = o >= 5 ? h : w, uh = o >= 5 ? w : h;
        std::vector<float> map(6);
        for (int i = 0; i < 6; ++i) map[size_t(i)] = float(i);  // value = index of the upright pixel
        BokehOptions opt;
        std::vector<float> depth;
        float focus = 0.0f;
        depth_for_scene(map, uw, uh, w, h, o, opt, depth, focus);
        for (int i = 0; i < 6; ++i) {
            const int j = expected[o][size_t(i)];
            CHECK_MSG(depth.size() == 6 && std::fabs(depth[size_t(j)] - float(i)) < 1e-4f,  // bilinear, rounding
                      "Orientation " + std::to_string(o) + ", pixel " + std::to_string(i));
            float x = float(j % w) + 0.5f - w / 2.0f, y = float(j / w) + 0.5f - h / 2.0f;
            bokeh_upright(o, x, y);
            CHECK_MSG(x == float(i % uw) + 0.5f - uw / 2.0f && y == float(i / uw) + 0.5f - uh / 2.0f,
                      "bokeh_upright, orientation " + std::to_string(o) + ", pixel " + std::to_string(i));
        }
    }
}

// Half lens: surcharge 0 in the far half, full surcharge in the near one, soft in between; off at 0 dpt
TEST(bokeh_split_shift_has_two_zones) {
    BokehOptions o;
    CHECK(bokeh_split_shift(o, -1.0f, 0.0f) == 0.0f);
    o.split_diopter = 0.35f;
    o.near_m = 1.5f;
    o.split_angle_deg = 180.0f;  // near half on the left
    o.split_width = 0.1f;
    CHECK(bokeh_split_shift(o, 0.5f, 0.0f) == 0.0f);
    CHECK(std::fabs(bokeh_split_shift(o, -0.5f, 0.3f) - 0.35f * 1.5f) < 1e-5f);
    const float mid = bokeh_split_shift(o, 0.0f, 0.0f);
    CHECK(std::fabs(mid - 0.5f * 0.35f * 1.5f) < 1e-4f);
    o.split_pos = 0.5f;  // line shifted by 0.5 toward the near half
    CHECK(bokeh_split_shift(o, -0.3f, 0.0f) == 0.0f);
}

// The comparison of the values is complete: every field counts (DarkroomSession::update_bokeh then recomputes)
TEST(bokeh_options_compare_every_field) {
    const BokehOptions base;
    CHECK(base == BokehOptions{});
    auto differs = [&](auto set) {
        BokehOptions o;
        set(o);
        return !(o == base);
    };
    CHECK(differs([](BokehOptions& o) { o.blade_curvature = -0.2f; }));
    CHECK(differs([](BokehOptions& o) { o.squeeze = 1.5f; }));
    CHECK(differs([](BokehOptions& o) { o.apodization = 0.5f; }));
    CHECK(differs([](BokehOptions& o) { o.onion_amount = 0.1f; }));
    CHECK(differs([](BokehOptions& o) { o.onion_rings = 6.0f; }));
    CHECK(differs([](BokehOptions& o) { o.mask = BokehMask::Mesh; }));
    CHECK(differs([](BokehOptions& o) { o.mask_a = 1.0f; }));
    CHECK(differs([](BokehOptions& o) { o.mask_b = 1.0f; }));
    CHECK(differs([](BokehOptions& o) { o.mask_angle_deg = 5.0f; }));
    CHECK(differs([](BokehOptions& o) { o.split_diopter = 0.3f; }));
    CHECK(differs([](BokehOptions& o) { o.split_angle_deg = 0.0f; }));
    CHECK(differs([](BokehOptions& o) { o.split_pos = 0.2f; }));
    CHECK(differs([](BokehOptions& o) { o.split_width = 0.3f; }));
    CHECK(differs([](BokehOptions& o) { o.max_kernel_px = 16; }));
    CHECK(differs([](BokehOptions& o) { o.mask_c = 1.0f; }));
    CHECK(differs([](BokehOptions& o) { o.blade_skew = 0.2f; }));
    CHECK(differs([](BokehOptions& o) { o.ring_power = 14.0f; }));
    CHECK(differs([](BokehOptions& o) { o.core_amount = 2.0f; }));
    CHECK(differs([](BokehOptions& o) { o.skew = 0.5f; }));
    CHECK(differs([](BokehOptions& o) { o.skew_angle_deg = 30.0f; }));
    CHECK(differs([](BokehOptions& o) { o.spherical_chroma = 0.4f; }));
    CHECK(differs([](BokehOptions& o) { o.split_band = 0.3f; }));
}

// The names of the masks in the app's adjustment JSON
TEST(bokeh_parse_reads_wave3_values) {
    BokehOptions o;
    std::string err;
    const std::string json = R"({"bokeh": {"depth": "/x.depth", "mask": "sieve", "maskA": 16, "maskB": 0.45,
        "maskAngleDeg": 30, "squeeze": 1.5, "bladeCurvature": -0.45, "apodization": 0.5, "onionAmount": 0.25,
        "onionRings": 8, "splitDiopter": 0.35, "splitAngleDeg": 90, "splitPos": -0.2, "splitWidth": 0.2,
        "maxKernelPx": 16}})";
    CHECK_MSG(parse_bokeh(json, o, err), err);
    CHECK(o.on && o.mask == BokehMask::Sieve && o.mask_a == 16.0f && o.mask_b == 0.45f && o.mask_angle_deg == 30.0f);
    CHECK(o.squeeze == 1.5f && o.blade_curvature == -0.45f && o.apodization == 0.5f && o.onion_amount == 0.25f);
    CHECK(o.split_diopter == 0.35f && o.split_angle_deg == 90.0f && o.split_pos == -0.2f && o.split_width == 0.2f);
    CHECK(o.max_kernel_px == 16);
    CHECK(!parse_bokeh(R"({"bokeh": {"depth": "/x.depth", "mask": "herz"}})", o, err));
    CHECK_MSG(parse_bokeh(R"({"bokeh": {"depth": "/x.depth"}})", o, err), err);
    CHECK(o.mask == BokehMask::Disc && o.max_kernel_px == kBokehMaxKernelPx && o.squeeze == 1.0f);
}

// Build rule P14 (docs/42 §8.2): when the lens is changed, nothing from the pass of the previous one is reused.
// The result for a lens is the same whether another one was computed before or not (CPU and GPU).
TEST(bokeh_lens_change_reuses_nothing) {
    if (!std::ifstream(kRefDir + "/meta.json")) {
        ::nlg::test::skip(kRefDir + " is missing");
        return;
    }
    nlg::json::Value meta;
    std::string err;
    CHECK_MSG(nlg::test::read_json(kRefDir + "/meta.json", meta, err), err);
    const int w = int(meta["width"].num()), h = int(meta["height"].num());
    const float um = float(meta["umPerPx"].num());
    std::vector<float> scene;
    CHECK(read_floats(kRefDir + "/scene.bin", size_t(w) * h * 3, scene));
    BokehOptions first, second;
    first.on = second.on = true;
    first.depth_path = second.depth_path = kRefDir + "/depth.depth";
    first.f_number = second.f_number = 1.8f;
    first.mask = BokehMask::Twin;
    first.mask_a = 0.32f;
    first.mask_b = 0.62f;
    first.max_kernel_px = 16;
    second.mask = BokehMask::Crescent;
    second.mask_a = 0.45f;
    second.mask_b = 0.85f;
    nlg::vk::Context ctx;
    CHECK_MSG(nlg::vk::create_context(ctx, err), err);
    for (const nlg::vk::Context* use : {static_cast<const nlg::vk::Context*>(nullptr), static_cast<const nlg::vk::Context*>(&ctx)}) {
        std::vector<float> alone = scene, before = scene, after = scene;
        CHECK_MSG(apply_bokeh(alone, w, h, 1, um, second, err, use), err);
        CHECK_MSG(apply_bokeh(before, w, h, 1, um, first, err, use), err);
        CHECK_MSG(apply_bokeh(after, w, h, 1, um, second, err, use), err);
        CHECK(alone == after);
        CHECK(alone != before);
    }
    nlg::vk::destroy_context(ctx);
}


// --- Lenses of wave 4 (docs/43 §10) ------------------------------------------------------------------------

namespace {

// Kernel value at the position share · radius in direction deg (0° right, 90° down)
float at_polar(const std::vector<float>& k, int size, float radius, float share, float deg) {
    const int c = size / 2;
    const float a = deg * 3.14159265f / 180.0f;
    const int y = c + int(std::lround(share * radius * std::sin(a))), x = c + int(std::lround(share * radius * std::cos(a)));
    return k[size_t(y) * size + x];
}

// Number of contiguous open pieces from the center to the right
int runs_right(const std::vector<float>& k, int size) {
    const int c = size / 2;
    int n = 0;
    bool on = false;
    for (int j = c; j < size; ++j) {
        const bool now = k[size_t(c) * size + j] > 1e-9f;
        if (now && !on) ++n;
        on = now;
    }
    return n;
}

double total_of(const std::vector<float>& k) {
    double t = 0.0;
    for (float v : k) t += v;
    return t;
}

}  // namespace

// Serra: sawtooth blades; Bulla: thin edge; Nimbus: bright core; Devia: one-sided brighter, mirrored in front
TEST(bokeh_wave4_profiles) {
    int size = 0;
    BokehOptions saw;
    saw.blades = 6;
    saw.blade_skew = 0.28f;
    const std::vector<float> ks = bokeh_kernel(-40.0f, saw, size);
    CHECK(at_polar(ks, size, 40.0f, 0.85f, 27.0f) > 0.0f);   // just before the corner at 30° the edge reaches far out
    CHECK(at_polar(ks, size, 40.0f, 0.85f, 33.0f) == 0.0f);  // behind it the next blade begins further inside
    CHECK(at_polar(ks, size, 40.0f, 0.65f, 33.0f) > 0.0f);

    BokehOptions ring;
    ring.ring = 0.75f;
    const std::vector<float> old = bokeh_kernel(-30.0f, ring, size);
    ring.ring_power = 14.0f;
    const std::vector<float> thin = bokeh_kernel(-30.0f, ring, size);
    const int c = size / 2;
    CHECK(thin[size_t(c) * size + c + 21] < 0.5f * old[size_t(c) * size + c + 21]);
    CHECK(thin[size_t(c) * size + c + 28] > old[size_t(c) * size + c + 28]);
    CHECK(std::fabs(total_of(thin) - 1.0) < 1e-4);

    BokehOptions core;
    core.core_amount = 3.0f;
    const std::vector<float> kc = bokeh_kernel(-30.0f, core, size);
    CHECK(std::fabs(kc[size_t(c) * size + c] / kc[size_t(c) * size + c + 27] - 4.0f) < 0.15f);

    BokehOptions sk;
    sk.skew = 0.8f;
    int size2 = 0;
    const std::vector<float> back = bokeh_kernel(-30.0f, sk, size), front = bokeh_kernel(30.0f, sk, size2);
    CHECK(size == size2);
    const float ratio = back[size_t(c) * size + c + 24] / back[size_t(c) * size + c - 24];
    CHECK(std::fabs(ratio - (1.0f + 0.64f) / (1.0f - 0.64f)) < 0.3f);
    float worst = 0.0f;
    for (size_t i = 0; i < back.size(); ++i) worst = std::max(worst, std::fabs(front[i] - back[back.size() - 1 - i]));
    CHECK(worst < 1e-6f);
}

// Tinctura: red gets the bright edge behind the focus, blue the soft profile; green stays as without spherochromatism
TEST(bokeh_spherochromatism_differs_per_channel) {
    BokehOptions o, plain;
    o.spherical_chroma = 0.5f;
    int size = 0;
    const std::vector<float> red = bokeh_kernel(-20.0f, o, size, 0);
    const std::vector<float> green = bokeh_kernel(-20.0f, o, size, 1);
    const std::vector<float> blue = bokeh_kernel(-20.0f, o, size, 2);
    CHECK(green == bokeh_kernel(-20.0f, plain, size));
    const int c = size / 2;
    const size_t rim = size_t(c) * size + c + 18, mid = size_t(c) * size + c;
    CHECK(red[rim] > 1.5f * red[mid]);    // bright edge
    CHECK(blue[mid] > 1.5f * blue[rim]);  // soft: brighter toward the center
    CHECK(bokeh_kernel(20.0f, o, size, 0) == blue);  // swapped in front of the focal plane
    CHECK(std::fabs(total_of(red) - 1.0) < 1e-4 && std::fabs(total_of(blue) - 1.0) < 1e-4);
}

// Fascia: near band around the dividing line; outside it the measured focus depth applies.
TEST(bokeh_strip_diopter_has_a_near_band) {
    BokehOptions s;
    s.split_diopter = 0.35f;
    s.near_m = 1.5f;
    s.split_width = 0.1f;
    s.split_band = 0.3f;
    CHECK(std::fabs(bokeh_split_shift(s, 0.0f, 0.4f) - 0.35f * 1.5f) < 1e-5f);  // in the band
    CHECK(bokeh_split_shift(s, -0.8f, 0.0f) == 0.0f && bokeh_split_shift(s, 0.8f, 0.0f) == 0.0f);
    CHECK(std::fabs(bokeh_split_shift(s, 0.3f, 0.0f) - 0.5f * 0.35f * 1.5f) < 1e-4f);  // edge of the band: half surcharge
}

// The new masks: shape per mask (like the lab tests in lab/tests/test_bokeh.py)
TEST(bokeh_wave4_masks) {
    int size = 0;
    auto make = [&](BokehMask m, float a, float b, float c, float r, int channel = 1) {
        BokehOptions o;
        o.mask = m;
        o.mask_a = a;
        o.mask_b = b;
        o.mask_c = c;
        return bokeh_kernel(-r, o, size, channel);
    };
    // Aranea: center shading and four struts
    std::vector<float> k = make(BokehMask::Spider, 0.35f, 4.0f, 0.1f, 40.0f);
    CHECK(at_polar(k, size, 40.0f, 0.2f, 45.0f) == 0.0f && at_polar(k, size, 40.0f, 0.7f, 45.0f) > 0.0f);
    for (float deg : {0.0f, 90.0f, 180.0f, 270.0f}) CHECK(at_polar(k, size, 40.0f, 0.7f, deg) == 0.0f);
    // Trichroma: one hole per channel, offset by 120° (red at the top)
    for (int ch = 0; ch < 3; ++ch) {
        k = make(BokehMask::Trichroma, 0.3f, 0.5f, 0.0f, 30.0f, ch);
        double cx, cy;
        centroid(k, size, cx, cy);
        const double th = 2.0 * 3.14159265358979 * ch / 3.0 - 3.14159265358979 / 2.0;
        CHECK(std::fabs(cx - 15.0 * std::cos(th)) < 0.6 && std::fabs(cy - 15.0 * std::sin(th)) < 0.6);
        CHECK(std::fabs(total_of(k) - 1.0) < 1e-4);
    }
    // Iris: blue inside, green in between, red outside
    const std::vector<float> red = make(BokehMask::ChromaRings, 0.58f, 0.82f, 0.1f, 40.0f, 0);
    const std::vector<float> green = make(BokehMask::ChromaRings, 0.58f, 0.82f, 0.1f, 40.0f, 1);
    const std::vector<float> blue = make(BokehMask::ChromaRings, 0.58f, 0.82f, 0.1f, 40.0f, 2);
    const int c = size / 2;
    CHECK(blue[size_t(c) * size + c] > 0.0f && green[size_t(c) * size + c] == 0.0f && red[size_t(c) * size + c] == 0.0f);
    CHECK(green[size_t(c) * size + c + 28] > 0.0f && red[size_t(c) * size + c + 28] == 0.0f);
    CHECK(red[size_t(c) * size + c + 38] > 0.0f && blue[size_t(c) * size + c + 38] == 0.0f);
    // Cochlea (helix): one arm with 2.5 turns; Cyclos: four rings; Tigris without wave like horizontal stripes
    k = make(BokehMask::Spiral, 2.5f, 0.45f, 1.0f, 60.0f);
    CHECK(runs_right(k, size) == 2 || runs_right(k, size) == 3);
    k = make(BokehMask::Rings, 4.0f, 0.5f, 0.0f, 60.0f);
    CHECK(runs_right(k, size) == 4 && k[size_t(size / 2) * size + size / 2] > 0.0f);
    // Tessella: neighboring cells alternate
    k = make(BokehMask::Checker, 6.0f, 0.0f, 0.0f, 60.0f);
    CHECK(k[size_t(size / 2 + 10) * size + size / 2 + 10] > 0.0f && k[size_t(size / 2 + 10) * size + size / 2 - 10] == 0.0f);
    // Crux: arms to the edge, fields in between dark
    k = make(BokehMask::Spokes, 0.13f, 2.0f, 0.0f, 30.0f);
    for (float deg : {0.0f, 90.0f, 180.0f, 270.0f}) CHECK(at_polar(k, size, 30.0f, 0.9f, deg) > 0.0f);
    for (float deg : {45.0f, 135.0f, 225.0f, 315.0f}) CHECK(at_polar(k, size, 30.0f, 0.5f, deg) == 0.0f);
    // Flora: nothing outside the pupil, about 21 · b² of the area open
    k = make(BokehMask::Phyllo, 21.0f, 0.1f, 0.0f, 60.0f);
    int open = 0;
    for (float v : k) open += v > 0.5f * *std::max_element(k.begin(), k.end()) ? 1 : 0;
    CHECK(std::fabs(double(open) / (3.14159265 * 60.0 * 60.0) - 21.0 * 0.01) < 0.03);
    // Tigris: five stripes in the center column, one in the middle
    k = make(BokehMask::Stripes, 5.0f, 0.5f, 0.12f, 60.0f);
    int stripes = 0;
    bool on = false;
    for (int i = 0; i < size; ++i) {
        const bool now = k[size_t(i) * size + size / 2] > 1e-9f;
        if (now && !on) ++stripes;
        on = now;
    }
    CHECK(stripes == 5 && k[size_t(size / 2) * size + size / 2] > 0.0f);
    // Fractus: center square with half the edge length b / 3
    k = make(BokehMask::Carpet, 2.0f, 0.9f, 0.0f, 90.0f);
    int half = 0;
    while (k[size_t(size / 2) * size + size / 2 + half] > 0.0f) ++half;
    CHECK(std::abs(half - 27) <= 2);
}

// The names of the new values and masks in the app's adjustment JSON
TEST(bokeh_parse_reads_wave4_values) {
    BokehOptions o;
    std::string err;
    const std::string json = R"({"bokeh": {"depth": "/x.depth", "mask": "spider", "maskA": 0.35, "maskB": 4, "maskC": 0.1,
        "rotationDeg": 45, "bladeSkew": 0.28, "ringPower": 14, "coreAmount": 3, "skew": 0.85, "skewAngleDeg": 35,
        "sphericalChroma": 0.4, "splitBand": 0.3}})";
    CHECK_MSG(parse_bokeh(json, o, err), err);
    CHECK(o.mask == BokehMask::Spider && o.mask_a == 0.35f && o.mask_b == 4.0f && o.mask_c == 0.1f);
    CHECK(o.rotation_deg == 45.0f && o.blade_skew == 0.28f && o.ring_power == 14.0f && o.core_amount == 3.0f);
    CHECK(o.skew == 0.85f && o.skew_angle_deg == 35.0f && o.spherical_chroma == 0.4f);
    CHECK(o.split_band == 0.3f);
    for (const char* name : {"trichroma", "chromarings", "spiral", "checker", "rings", "spokes", "phyllo", "stripes", "carpet"}) {
        BokehMask m = BokehMask::Disc;
        CHECK_MSG(bokeh_mask_from_name(name, m), name);
        CHECK(m != BokehMask::Disc);
    }
    BokehMask last = BokehMask::Disc;
    CHECK(bokeh_mask_from_name("carpet", last) && int(last) == kBokehMaskCount - 1);
    CHECK_MSG(parse_bokeh(R"({"bokeh": {"depth": "/x.depth"}})", o, err), err);
    CHECK(o.ring_power == 6.0f && o.split_band == 0.0f && o.blade_skew == 0.0f);  // defaults: as before wave 4
}

// Viewfinder bokeh (film/view_bokeh.cpp): states of prepare without a surface. Off, build, unchanged generation,
// binding again after forget_views, rebuild with another lens and f-number at the same size (the size-only images
// stay), new size, off again.
TEST(bokeh_viewfinder_prepare_states) {
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err), err);
    if (!ctx.device) return;
    {
        const VkImageUsageFlags usage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
        nlg::vk::Image scene, out;
        CHECK_MSG(nlg::vk::create_image(ctx, nlg::vk::ImageKind::Tex2D, VK_FORMAT_R16G16B16A16_SFLOAT, 320, 240, 1, usage,
                                        scene, err), err);
        CHECK_MSG(nlg::vk::create_image(ctx, nlg::vk::ImageKind::Tex2D, VK_FORMAT_R16G16B16A16_SFLOAT, 320, 240, 1, usage,
                                        out, err), err);
        nlg::preview::ViewBokeh vb(ctx);
        nlg::preview::ViewBokehParams p;
        CHECK(vb.prepare(320, 240, 20.0f, p, scene.view, out.view, err) && !vb.active());  // off
        p.on = true;
        p.depth_w = 64;
        p.depth_h = 48;
        p.depth.resize(size_t(p.depth_w) * p.depth_h);
        for (int y = 0; y < p.depth_h; ++y)
            for (int x = 0; x < p.depth_w; ++x)
                p.depth[size_t(y) * p.depth_w + x] = 0.1f + 0.8f * float(x) / float(p.depth_w);
        p.f_number = 1.4f;
        p.lca_um = 60.0f;
        p.generation = 1;
        CHECK_MSG(vb.prepare(320, 240, 20.0f, p, scene.view, out.view, err) && vb.active(), err);
        CHECK_MSG(vb.prepare(320, 240, 20.0f, p, scene.view, out.view, err) && vb.active(), err);  // unchanged
        vb.forget_views();
        CHECK_MSG(vb.prepare(320, 240, 20.0f, p, scene.view, out.view, err) && vb.active(), err);  // bind again
        p.mask = int(BokehMask::Slit);
        p.mask_a = 0.14f;
        p.generation = 2;
        CHECK_MSG(vb.prepare(320, 240, 20.0f, p, scene.view, out.view, err) && vb.active(), err);  // other lens
        p.f_number = 2.0f;
        p.generation = 3;
        CHECK_MSG(vb.prepare(320, 240, 20.0f, p, scene.view, out.view, err) && vb.active(), err);  // other f-number
        p.generation = 4;
        CHECK_MSG(vb.prepare(160, 120, 20.0f, p, scene.view, out.view, err) && vb.active(), err);  // smaller output
        p.on = false;
        p.generation = 5;
        CHECK(vb.prepare(160, 120, 20.0f, p, scene.view, out.view, err) && !vb.active());
        nlg::vk::destroy_image(ctx, scene);
        nlg::vk::destroy_image(ctx, out);
    }
    nlg::vk::destroy_context(ctx);
}

// VF-10: a new depth goes into the staging buffer and is copied in record(). If that command buffer is thrown away
// (frame failed before submit), invalidate() makes the next record() copy it again. A rebuild uploads the depth at
// once; then invalidate() has nothing to copy.
TEST(bokeh_viewfinder_depth_survives_discarded_frame) {
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err), err);
    if (!ctx.device) return;
    {
        const VkImageUsageFlags usage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
        nlg::vk::Image scene, out;
        CHECK_MSG(nlg::vk::create_image(ctx, nlg::vk::ImageKind::Tex2D, VK_FORMAT_R16G16B16A16_SFLOAT, 320, 240, 1, usage,
                                        scene, err), err);
        CHECK_MSG(nlg::vk::create_image(ctx, nlg::vk::ImageKind::Tex2D, VK_FORMAT_R16G16B16A16_SFLOAT, 320, 240, 1, usage,
                                        out, err), err);
        nlg::preview::ViewBokeh vb(ctx);
        nlg::preview::ViewBokehParams p;
        p.on = true;
        p.depth_w = 64;
        p.depth_h = 48;
        p.depth.resize(size_t(p.depth_w) * p.depth_h);
        auto fill = [&](bool mirrored) {
            for (int y = 0; y < p.depth_h; ++y)
                for (int x = 0; x < p.depth_w; ++x) {
                    const float t = float(mirrored ? p.depth_w - 1 - x : x) / float(p.depth_w - 1);
                    p.depth[size_t(y) * p.depth_w + x] = 0.1f + 0.8f * t;
                }
        };
        fill(false);
        p.f_number = 1.4f;
        p.generation = 1;
        CHECK_MSG(vb.prepare(320, 240, 20.0f, p, scene.view, out.view, err) && vb.active(), err);  // build
        CHECK(vb.depth_pending());  // a build stages kernels and depth for the next record() (VF-08)
        vb.invalidate();
        CHECK(vb.depth_pending());  // still staged after a discarded frame
        fill(true);  // same range: only the depth is new
        p.generation = 2;
        CHECK_MSG(vb.prepare(320, 240, 20.0f, p, scene.view, out.view, err) && vb.active(), err);
        CHECK(vb.depth_pending());
        const float push[8] = {1, 0, 0, 1, 0, 0, 0, 0};
        {
            nlg::vk::OneShot job(ctx);
            VkCommandBuffer cmd = job.begin(err);
            CHECK_MSG(cmd != VK_NULL_HANDLE, err);
            CHECK_MSG(vb.record(cmd, push, err), err);
            vkEndCommandBuffer(cmd);  // thrown away: never submitted
        }
        CHECK(!vb.depth_pending());
        vb.invalidate();
        CHECK(vb.depth_pending());  // copied again with the next frame
        nlg::vk::destroy_image(ctx, scene);
        nlg::vk::destroy_image(ctx, out);
    }
    nlg::vk::destroy_context(ctx);
}

// VF-09: vfbokeh_norm reads the ¼ sums with 4 output pixels per texel, as the passes that fill them. Scene: ramp
// 0.01 · x (linear, so the blur keeps it), sharp strip on the left, the rest blurred. Bias (output − scene) in the
// middle of the blurred part, at 808 × 1080 (multiple of 4) and 810 × 1082 (sums 203 texels for 810 px): before, the
// 810 run read the sums up to 2 px too far right, a bias of ≈ 0.01 per px.
TEST(bokeh_viewfinder_sums_scale_odd_size) {
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err), err);
    if (!ctx.device) return;
    auto bias = [&](uint32_t w, uint32_t h) {
        double sum = 0.0;
        int n = 0;
        const VkImageUsageFlags usage =
            VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
        nlg::vk::Image scene, out;
        nlg::vk::Buffer rb;
        CHECK_MSG(nlg::vk::create_image(ctx, nlg::vk::ImageKind::Tex2D, VK_FORMAT_R16G16B16A16_SFLOAT, w, h, 1, usage,
                                        scene, err), err);
        CHECK_MSG(nlg::vk::create_image(ctx, nlg::vk::ImageKind::Tex2D, VK_FORMAT_R16G16B16A16_SFLOAT, w, h, 1, usage,
                                        out, err), err);
        std::vector<uint16_t> px(size_t(w) * h * 4);
        for (uint32_t y = 0; y < h; ++y)
            for (uint32_t x = 0; x < w; ++x)
                for (int c = 0; c < 4; ++c)
                    px[(size_t(y) * w + x) * 4 + c] = nlg::preview::float_to_half(c < 3 ? 0.01f * (float(x) + 0.5f) : 1.0f);
        CHECK_MSG(nlg::vk::upload_image(ctx, scene, px.data(), px.size() * 2, err), err);
        CHECK_MSG(nlg::vk::create_host_buffer(ctx, px.size() * 2, VK_BUFFER_USAGE_TRANSFER_DST_BIT, rb, err, true), err);
        {
            nlg::preview::ViewBokeh vb(ctx);
            nlg::preview::ViewBokehParams p;
            p.on = true;
            p.depth_w = 64;
            p.depth_h = 64;
            p.depth.resize(size_t(p.depth_w) * p.depth_h);
            for (int y = 0; y < p.depth_h; ++y)
                for (int x = 0; x < p.depth_w; ++x) p.depth[size_t(y) * p.depth_w + x] = x < 16 ? 0.9f : 0.1f;
            p.focus_u = 0.1f;  // sharp: the near strip on the left
            p.f_number = 2.8f;
            p.generation = 1;
            CHECK_MSG(vb.prepare(w, h, 20.0f, p, scene.view, out.view, err) && vb.active(), err);
            const float push[8] = {1, 0, 0, 0, 0, 1, 0, 0};  // output → camera buffer: identity
            nlg::vk::OneShot job(ctx);
            VkCommandBuffer cmd = job.begin(err);
            CHECK_MSG(cmd != VK_NULL_HANDLE, err);
            CHECK_MSG(vb.record(cmd, push, err), err);
            nlg::vk::transition(cmd, out.image, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                                VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
            VkBufferImageCopy region{};
            region.imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
            region.imageExtent = {w, h, 1};
            vkCmdCopyImageToBuffer(cmd, out.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, rb.buffer, 1, &region);
            CHECK_MSG(job.submit_and_wait(err), err);
            nlg::vk::invalidate_for_host(ctx, rb);
            const auto* o = static_cast<const uint16_t*>(rb.mapped);
            for (uint32_t y = h * 3 / 8; y < h * 5 / 8; ++y)
                for (uint32_t x = w * 55 / 100; x < w * 80 / 100; ++x) {
                    const size_t i = (size_t(y) * w + x) * 4;
                    sum += nlg::preview::half_to_float(o[i + 1]) - 0.01 * (double(x) + 0.5);
                    ++n;
                }
        }
        nlg::vk::destroy_buffer(ctx, rb);
        nlg::vk::destroy_image(ctx, scene);
        nlg::vk::destroy_image(ctx, out);
        return n ? sum / n : 1e9;
    };
    const double b808 = bias(808, 1080), b810 = bias(810, 1082);
    std::printf("    bias of the blurred ramp: 808 × 1080 %.5f, 810 × 1082 %.5f\n", b808, b810);
    CHECK_MSG(std::fabs(b808) < 0.006, "blurred ramp shifted at 808 px");
    CHECK_MSG(std::fabs(b810 - b808) < 0.003, "sums read with the wrong scale at 810 px");
    nlg::vk::destroy_context(ctx);
}
