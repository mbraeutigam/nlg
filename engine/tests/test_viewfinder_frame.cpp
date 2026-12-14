// Pixel tests of the real viewfinder path (docs/49 TST-06): Viewfinder::frame with a camera-like AHardwareBuffer that
// the test fills, displayed through a swapchain on the window of an AImageReader that the test reads back. No camera
// and no screen are needed.
#include <android/hardware_buffer.h>
#include <media/NdkImageReader.h>
#include <unistd.h>

#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <functional>
#include <string>
#include <vector>

#include "color_util.h"
#include "develop/bokeh.h"
#include "develop/plate_light.h"
#include "film/pack.h"  // float_to_half
#include "film/view_bokeh.h"
#include "film/film_extras.h"
#include "film/film_pass.h"
#include "film/tables.h"
#include "nlg_test.h"
#include "test_sets.h"
#include "viewfinder/viewfinder.h"
#include "vk/context.h"
#include "vk/resources.h"

namespace {

using Rgb = std::array<double, 3>;  // 8-bit sRGB values

const std::string kPackRef = std::string(kRoot) + "pack_ref/";

// Display surface without a screen: the window of an AImageReader (RGBA 8888, CPU read)
struct ReaderWindow {
    AImageReader* reader = nullptr;
    ANativeWindow* window = nullptr;  // belongs to the reader
    int w = 0, h = 0;

    ReaderWindow(int width, int height) : w(width), h(height) {
        const uint64_t usage = AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN | AHARDWAREBUFFER_USAGE_GPU_COLOR_OUTPUT;
        if (AImageReader_newWithUsage(w, h, AIMAGE_FORMAT_RGBA_8888, usage, 6, &reader) != AMEDIA_OK) reader = nullptr;
        if (reader && AImageReader_getWindow(reader, &window) != AMEDIA_OK) window = nullptr;
    }
    ~ReaderWindow() {
        if (reader) AImageReader_delete(reader);
    }
    ReaderWindow(const ReaderWindow&) = delete;
    ReaderWindow& operator=(const ReaderWindow&) = delete;

    // Newest displayed image as tight RGBA rows; false if none arrives within 2 s
    bool latest(std::vector<uint8_t>& rgba) const {
        for (int i = 0; i < 200; ++i) {
            AImage* img = nullptr;
            if (AImageReader_acquireLatestImage(reader, &img) == AMEDIA_OK && img) {
                uint8_t* data = nullptr;
                int len = 0, stride = 0;
                const bool ok = AImage_getPlaneData(img, 0, &data, &len) == AMEDIA_OK &&
                                AImage_getPlaneRowStride(img, 0, &stride) == AMEDIA_OK && data &&
                                len >= stride * (h - 1) + w * 4;
                if (ok) {
                    rgba.resize(size_t(w) * h * 4);
                    for (int y = 0; y < h; ++y) std::memcpy(&rgba[size_t(y) * w * 4], data + size_t(y) * stride, size_t(w) * 4);
                }
                AImage_delete(img);
                return ok;
            }
            usleep(10000);
        }
        return false;
    }
};

// Camera buffer as the camera delivers it to the viewfinder: RGBA 8888, sampled by the GPU, filled by the test
struct CameraBuffer {
    AHardwareBuffer* buffer = nullptr;
    int w = 0, h = 0;

    CameraBuffer(int width, int height, const std::function<Rgb(int, int)>& color) : w(width), h(height) {
        AHardwareBuffer_Desc d{};
        d.width = uint32_t(w);
        d.height = uint32_t(h);
        d.layers = 1;
        d.format = AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM;
        d.usage = AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE | AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN;
        if (AHardwareBuffer_allocate(&d, &buffer) != 0) {
            buffer = nullptr;
            return;
        }
        AHardwareBuffer_describe(buffer, &d);
        void* p = nullptr;
        if (AHardwareBuffer_lock(buffer, AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN, -1, nullptr, &p) != 0 || !p) return;
        for (int y = 0; y < h; ++y)
            for (int x = 0; x < w; ++x) {
                const Rgb c = color(x, y);
                uint8_t* px = static_cast<uint8_t*>(p) + (size_t(y) * d.stride + x) * 4;
                for (int k = 0; k < 3; ++k) px[k] = uint8_t(c[size_t(k)]);
                px[3] = 255;
            }
        AHardwareBuffer_unlock(buffer, nullptr);
    }
    ~CameraBuffer() {
        if (buffer) AHardwareBuffer_release(buffer);
    }
    CameraBuffer(const CameraBuffer&) = delete;
    CameraBuffer& operator=(const CameraBuffer&) = delete;
};

// Mean 8-bit colour of the square patch (side n) around (cx, cy)
Rgb patch(const std::vector<uint8_t>& rgba, int w, int cx, int cy, int n) {
    Rgb s{};
    for (int y = cy - n / 2; y < cy - n / 2 + n; ++y)
        for (int x = cx - n / 2; x < cx - n / 2 + n; ++x)
            for (int k = 0; k < 3; ++k) s[size_t(k)] += rgba[(size_t(y) * w + x) * 4 + k];
    for (double& v : s) v /= double(n) * n;
    return s;
}

double max_diff(const Rgb& a, const Rgb& b) {
    return std::max({std::fabs(a[0] - b[0]), std::fabs(a[1] - b[1]), std::fabs(a[2] - b[2])});
}

// 8-bit sRGB → CIELAB
void srgb8_lab(const Rgb& c, double lab[3]) {
    float lin[3];
    for (int k = 0; k < 3; ++k) {
        const double v = c[size_t(k)] / 255.0;
        lin[k] = float(v <= 0.04045 ? v / 12.92 : std::pow((v + 0.055) / 1.055, 2.4));
    }
    nlg::test::to_lab(lin, lab);
}

// Quadrants of the image in reading order: top left, top right, bottom left, bottom right
using Quads = std::array<Rgb, 4>;

Quads quads_of(const std::vector<uint8_t>& rgba, int w, int h) {
    const int n = std::max(2, w / 8);
    return {patch(rgba, w, w / 4, h / 4, n), patch(rgba, w, 3 * w / 4, h / 4, n), patch(rgba, w, w / 4, 3 * h / 4, n),
            patch(rgba, w, 3 * w / 4, 3 * h / 4, n)};
}

// Where the quadrants of the camera image land on the screen: the camera image turned clockwise by rotation, then
// mirrored horizontally (front camera). Written from the definition, independent of fill_transform.
Quads expected_quads(const Quads& cam, int rotation, bool mirror) {
    // Corner positions (col, row) ∈ {0, 1}²; a clockwise quarter turn sends (c, r) to (1 − r, c)
    Quads out{};
    for (int i = 0; i < 4; ++i) {
        int c = i % 2, r = i / 2;
        for (int k = 0; k < rotation / 90; ++k) {
            const int nc = 1 - r, nr = c;
            c = nc;
            r = nr;
        }
        if (mirror) c = 1 - c;
        out[size_t(r * 2 + c)] = cam[size_t(i)];
    }
    return out;
}

// Viewfinder on a reader window with a running clock; frame() and the newest displayed image in one call
struct Harness {
    nlg::vk::Context ctx;
    std::unique_ptr<ReaderWindow> rw;
    std::unique_ptr<nlg::viewfinder::Viewfinder> vf;
    int64_t ts = 1'000'000'000;
    std::string skip;  // why the harness cannot run (no AImageReader, no swapchain on its window)

    Harness(int w, int h) {
        std::string err;
        if (!nlg::vk::create_context(ctx, err, {true})) {
            skip = "no Vulkan context: " + err;
            return;
        }
        rw = std::make_unique<ReaderWindow>(w, h);
        if (!rw->window) {
            skip = "no AImageReader window";
            return;
        }
        vf = std::make_unique<nlg::viewfinder::Viewfinder>(ctx);
        if (!vf->attach(rw->window, err)) skip = "no swapchain on an AImageReader window: " + err;
    }
    ~Harness() {
        vf.reset();  // releases the window before the reader
        rw.reset();
        nlg::vk::destroy_context(ctx);
    }

    // Draws one frame; shown: whether it reached the display (frame() may hold the previous image)
    bool frame(const CameraBuffer& cam, std::vector<uint8_t>& img, bool& shown, std::string& err) {
        const uint64_t before = vf->stats().frames;
        ts += 33'333'333;
        if (!vf->frame(cam.buffer, ts, err)) return false;
        shown = vf->stats().frames > before;
        if (shown && !rw->latest(img)) return err = "no image in the reader", false;
        return true;
    }

    // Draws frames until three displayed images in a row agree (film pipeline built, prepasses and lift settled) and
    // differ from raw (the camera image without film); false after 20 s
    bool settle(const CameraBuffer& cam, const Quads& raw, std::vector<uint8_t>& img, std::string& err) {
        Quads prev{};
        int stable = 0;
        const auto end = std::chrono::steady_clock::now() + std::chrono::seconds(20);
        while (std::chrono::steady_clock::now() < end) {
            bool shown = false;
            if (!frame(cam, img, shown, err)) return false;
            if (!shown) continue;
            const Quads q = quads_of(img, rw->w, rw->h);
            bool black = true, is_raw = true, same = true;
            for (int i = 0; i < 4; ++i) {
                black = black && std::max({q[i][0], q[i][1], q[i][2]}) < 3.0;
                is_raw = is_raw && max_diff(q[i], raw[i]) < 4.0;
                same = same && max_diff(q[i], prev[i]) < 1.5;
            }
            prev = q;
            stable = !black && !is_raw && same ? stable + 1 : 0;
            if (stable >= 3) return true;
        }
        return err = "the viewfinder image did not settle within 20 s", false;
    }
};

const Quads kPrimaries{{{255, 0, 0}, {0, 255, 0}, {0, 0, 255}, {255, 255, 255}}};
// Bright pastel quadrants (meter value above the target of the lift, so the viewfinder lifts by 0 EV)
const Quads kPastel{{{240, 120, 100}, {120, 230, 130}, {110, 140, 240}, {245, 245, 245}}};

std::function<Rgb(int, int)> quadrant_pattern(const Quads& q, int w, int h) {
    return [q, w, h](int x, int y) { return q[size_t((y >= h / 2 ? 2 : 0) + (x >= w / 2 ? 1 : 0))]; };
}

// Film tables of a pack_ref set (factory settings of the look)
bool load_set(const char* set, nlg::preview::PreviewTables& t, std::string& skip) {
    const std::string dir = kPackRef + set;
    std::string err;
    if (!std::ifstream(dir + "/manifest.json")) return skip = dir + " is missing", false;
    if (!nlg::preview::load_from_directory(dir, t, err)) return skip = err, false;
    return true;
}

// Film output of the photo chain for the same camera image (OffscreenRenderer with camera input), with the values the
// viewfinder draws with (Viewfinder::frame, shown_of): viewfinder values, µm per pixel of the screen, whole format
nlg::preview::FilmSettings shown_like_viewfinder(nlg::preview::FilmSettings s, int w, int h) {
    s.camera_input = true;
    s.frame = 0;
    s.um_per_px = 36000.0f / float(std::max(w, h));
    s.frame_w = s.frame_h = 1.0f;
    return nlg::preview::viewfinder_settings(s, true);
}

}  // namespace

// TST-06: the camera image reaches the display in the right orientation for all four rotations, with and without
// mirroring (no film: pass-through, the quadrant colours stay exact).
TEST(viewfinder_frame_pixels) {
    constexpr int W = 128, H = 128;
    Harness hs(W, H);
    if (!hs.skip.empty()) SKIP(hs.skip);
    CameraBuffer cam(W, H, quadrant_pattern(kPrimaries, W, H));
    CHECK(cam.buffer != nullptr);
    if (!cam.buffer) return;
    std::string err;
    CHECK_MSG(hs.vf->set_film(nullptr, err), err);  // deliberately without film: no black start
    std::vector<uint8_t> img;
    for (int rotation : {0, 90, 180, 270})
        for (bool mirror : {false, true}) {
            hs.vf->set_orientation(rotation, mirror);
            bool shown = false;
            CHECK_MSG(hs.frame(cam, img, shown, err) && shown, err);
            if (!shown) continue;
            const Quads got = quads_of(img, W, H), want = expected_quads(kPrimaries, rotation, mirror);
            for (int i = 0; i < 4; ++i)
                CHECK_MSG(max_diff(got[size_t(i)], want[size_t(i)]) <= 3.0,
                          "rotation " + std::to_string(rotation) + (mirror ? " mirrored" : "") + ", quadrant " +
                              std::to_string(i) + ": got " + std::to_string(int(got[size_t(i)][0])) + "," +
                              std::to_string(int(got[size_t(i)][1])) + "," + std::to_string(int(got[size_t(i)][2])));
        }
    CHECK(hs.vf->stats().dropped == 0);
}

// TST-06: with a film the displayed image equals the photo chain (OffscreenRenderer, camera input) at the centre of
// each quadrant within ΔE 1.
TEST(viewfinder_frame_film_matches_offscreen) {
    constexpr int W = 192, H = 192;
    nlg::preview::PreviewTables tables;
    std::string skip;
    if (!load_set("warm400_neutral", tables, skip)) SKIP(skip);
    Harness hs(W, H);
    if (!hs.skip.empty()) SKIP(hs.skip);
    CameraBuffer cam(W, H, quadrant_pattern(kPastel, W, H));
    CHECK(cam.buffer != nullptr);
    if (!cam.buffer) return;
    std::string err;
    CHECK_MSG(hs.vf->set_film(&tables, err), err);
    std::vector<uint8_t> img;
    CHECK_MSG(hs.settle(cam, kPastel, img, err), err);
    if (img.empty()) return;
    CHECK_MSG(hs.vf->lift_need() <= 0.0, "test image too dark: the viewfinder lifts it");
    const Quads vf = quads_of(img, W, H);

    nlg::preview::FilmPass pass(hs.ctx);
    CHECK_MSG(pass.create(tables, err), err);
    pass.update(shown_like_viewfinder(pass.defaults(), W, H));
    nlg::preview::OffscreenRenderer r(hs.ctx, pass);
    std::vector<float> in(size_t(W) * H * 3);
    const auto pattern = quadrant_pattern(kPastel, W, H);
    for (int y = 0; y < H; ++y)
        for (int x = 0; x < W; ++x)
            for (int k = 0; k < 3; ++k) in[(size_t(y) * W + x) * 3 + k] = float(pattern(x, y)[size_t(k)] / 255.0);
    CHECK_MSG(r.set_input(in, W, H, err), err);
    std::vector<uint8_t> ref;
    CHECK_MSG(r.render_rgba8(ref, nullptr, err), err);
    if (ref.size() != img.size()) return;
    const Quads off = quads_of(ref, W, H);
    for (int i = 0; i < 4; ++i) {
        double a[3], b[3];
        srgb8_lab(vf[size_t(i)], a);
        srgb8_lab(off[size_t(i)], b);
        const double de = nlg::test::delta_e2000(a, b);
        std::printf("    quadrant %d: viewfinder %.1f %.1f %.1f, photo chain %.1f %.1f %.1f, ΔE %.2f\n", i, vf[size_t(i)][0],
                    vf[size_t(i)][1], vf[size_t(i)][2], off[size_t(i)][0], off[size_t(i)][1], off[size_t(i)][2], de);
        CHECK_MSG(de <= 1.0, "quadrant " + std::to_string(i));
    }
}

// Scratches are vertical in the upright photo, also on the portrait screen with the turned camera image: upright hold
// (EXIF 6) along the columns of the screen, phone held sideways (EXIF 1) along its rows.
TEST(viewfinder_scratches_are_upright) {
    constexpr int W = 512, H = 768;
    nlg::preview::PreviewTables tables;
    std::string skip;
    if (!load_set("warm400_neutral", tables, skip)) SKIP(skip);
    Harness hs(W, H);
    if (!hs.skip.empty()) SKIP(hs.skip);
    const Quads grey{{{120, 120, 120}, {120, 120, 120}, {120, 120, 120}, {120, 120, 120}}};
    CameraBuffer cam(H, W, quadrant_pattern(grey, H, W));  // landscape, like the sensor
    CHECK(cam.buffer != nullptr);
    if (!cam.buffer) return;
    std::string err;
    CHECK_MSG(hs.vf->set_film(&tables, err), err);
    hs.vf->set_orientation(90, false);
    auto s = hs.vf->film_settings();
    s.grain = 0.0f;
    s.scratches = 1.0f;
    hs.vf->set_film_settings(s);
    for (float exif : {6.0f, 1.0f}) {
        CHECK(hs.vf->set_module_inputs("dust", "orientation", &exif, 1));
        std::vector<uint8_t> img;
        CHECK_MSG(hs.settle(cam, grey, img, err), err);
        if (img.empty()) return;
        std::vector<double> cols(W), rows(H);  // mean green per column and per row
        for (int y = 0; y < H; ++y)
            for (int x = 0; x < W; ++x) {
                const double v = img[(size_t(y) * W + x) * 4 + 1];
                cols[size_t(x)] += v / H;
                rows[size_t(y)] += v / W;
            }
        auto range = [](const std::vector<double>& v) {
            const auto [lo, hi] = std::minmax_element(v.begin(), v.end());
            return *hi - *lo;
        };
        std::printf("    EXIF %.0f: columns differ by %.1f, rows by %.1f\n", exif, range(cols), range(rows));
        CHECK(exif == 6.0f ? range(cols) > 3.0 * range(rows) : range(rows) > 3.0 * range(cols));
    }
}

// The sheet of the spirit duplicator copy starts at the top of the upright photo (most dye, darkest), also on the turned
// and mirrored camera image: rear and front camera in the four holds of the phone (EXIF 1, 3, 6, 8).
TEST(viewfinder_spirit_copy_starts_at_the_top) {
    constexpr int W = 384, H = 512;
    nlg::preview::PreviewTables tables;
    std::string skip;
    if (!load_set("warm400_neutral", tables, skip)) SKIP(skip);
    Harness hs(W, H);
    if (!hs.skip.empty()) SKIP(hs.skip);
    const Quads grey{{{60, 60, 60}, {60, 60, 60}, {60, 60, 60}, {60, 60, 60}}};
    CameraBuffer cam(H, W, quadrant_pattern(grey, H, W));  // landscape, like the sensor
    CHECK(cam.buffer != nullptr);
    if (!cam.buffer) return;
    std::string err;
    CHECK_MSG(hs.vf->set_film(&tables, err), err);
    auto s = hs.vf->film_settings();
    s.grain = 0.0f;
    s.ev = -3.0f;  // dark: the dye follows the density of the print
    s.spirit_copy_amount = 1.0f;
    s.spirit_copy_run = 0.0f;
    s.spirit_copy_fade = 1.0f;
    hs.vf->set_film_settings(s);
    const Rgb o{0, 0, 0}, x{1, 1, 1};  // x: quadrants of the camera image at the top of the upright photo
    const std::vector<std::pair<float, Quads>> tops{
        {1.0f, {x, x, o, o}}, {3.0f, {o, o, x, x}}, {6.0f, {x, o, x, o}}, {8.0f, {o, x, o, x}}};
    for (const bool front : {false, true}) {
        hs.vf->set_orientation(front ? 270 : 90, front);
        for (const auto& [exif, top] : tops) {
            CHECK(hs.vf->set_module_inputs("spirit_copy", "orientation", &exif, 1));
            std::vector<uint8_t> img;
            CHECK_MSG(hs.settle(cam, grey, img, err), err);
            if (img.empty()) return;
            const Quads got = quads_of(img, W, H), lead = expected_quads(top, front ? 270 : 90, front);
            double start = 0.0, end = 0.0;  // mean green of the half at the top of the photo and of the other half
            for (size_t i = 0; i < 4; ++i) (lead[i][0] > 0.5 ? start : end) += got[i][1] / 2.0;
            std::printf("    %s EXIF %.0f: green at the start %.1f, at the end %.1f\n", front ? "front" : "rear ", exif, start, end);
            CHECK_MSG(end - start > 15.0, std::string(front ? "front" : "rear") + " EXIF " + std::to_string(int(exif)));
        }
    }
}

// A wet plate in lamp light exposes longer in the viewfinder as in the photo of the same scene (develop::set_plate_light),
// in daylight not at all. The camera image is dark: the viewfinder lifts it, the plate only adds its own part.
TEST(viewfinder_plate_exposes_like_photo) {
    constexpr int W = 192, H = 192;
    nlg::preview::PreviewTables tables;
    std::string skip;
    if (!load_set("warm400_neutral", tables, skip)) SKIP(skip);
    Harness hs(W, H);
    if (!hs.skip.empty()) SKIP(hs.skip);
    const Quads lamp{{{110, 70, 30}, {90, 60, 30}, {120, 70, 35}, {100, 55, 25}}};
    const Quads day{{{110, 110, 120}, {90, 100, 110}, {130, 125, 120}, {110, 110, 110}}};
    std::string err;
    CHECK_MSG(hs.vf->set_film(&tables, err), err);
    auto settings = hs.vf->film_settings();
    settings.grain = settings.halation = settings.bloom = settings.lateral_ca = 0.0f;
    settings.collodion_amount = 1.0f;
    settings.collodion_ortho = 0.35f;
    settings.collodion_edge = 0.0f;
    for (const bool night : {true, false}) {
        const Quads& q = night ? lamp : day;
        CameraBuffer cam(W, H, quadrant_pattern(q, W, H));
        CHECK(cam.buffer != nullptr);
        if (!cam.buffer) return;
        double shown[2] = {};
        for (const bool on : {false, true}) {
            settings.collodion_auto_exposure = on ? 1.0f : 0.0f;
            hs.vf->set_film_settings(settings);
            std::vector<uint8_t> img;
            for (int i = 0; i < 60; ++i) {  // 2 s: lift and plate are settled
                bool drawn = false;
                CHECK_MSG(hs.frame(cam, img, drawn, err), err);
            }
            CHECK_MSG(hs.settle(cam, q, img, err), err);
            if (img.empty()) return;
            for (const Rgb& c : quads_of(img, W, H)) shown[on] += std::pow(c[1] / 255.0, 2.2) / 4.0;
        }
        // Photo of the same scene: the light of the camera image with the full lift, measured like the development
        const double need = std::clamp(hs.vf->lift_need(), 0.0, 5.0);
        std::vector<float> in(size_t(W) * H * 3), xyz(in.size());
        const auto pattern = quadrant_pattern(q, W, H);
        for (int y = 0; y < H; ++y)
            for (int x = 0; x < W; ++x) {
                double lin[3];
                const size_t i = (size_t(y) * W + x) * 3;
                for (int k = 0; k < 3; ++k) {
                    in[i + k] = float(pattern(x, y)[size_t(k)] / 255.0);
                    lin[k] = std::pow((in[i + k] + 0.055) / 1.055, 2.4) * std::exp2(need);
                }
                xyz[i] = float(0.4124 * lin[0] + 0.3576 * lin[1] + 0.1805 * lin[2]);
                xyz[i + 1] = float(0.2126 * lin[0] + 0.7152 * lin[1] + 0.0722 * lin[2]);
                xyz[i + 2] = float(0.0193 * lin[0] + 0.1192 * lin[1] + 0.9505 * lin[2]);
            }
        nlg::preview::FilmPass pass(hs.ctx);
        CHECK_MSG(pass.create(tables, err), err);
        settings.encode_srgb = pass.defaults().encode_srgb;
        auto s = shown_like_viewfinder(settings, W, H);
        s.ev += float(need);
        nlg::develop::set_plate_light(pass, s, nlg::develop::light_grid(xyz, W, H, 1.0));
        pass.update(s);
        nlg::preview::OffscreenRenderer r(hs.ctx, pass);
        CHECK_MSG(r.set_input(in, W, H, err), err);
        std::vector<uint8_t> ref;
        CHECK_MSG(r.render_rgba8(ref, nullptr, err), err);
        double photo = 0.0;
        for (const Rgb& c : quads_of(ref, W, H)) photo += std::pow(c[1] / 255.0, 2.2) / 4.0;
        const double gain = std::log2(shown[1] / shown[0]), apart = std::log2(shown[1] / photo);
        std::printf("    %s: lift %.2f EV, plate in the viewfinder %+.2f EV, against the photo %+.3f EV\n",
                    night ? "lamp" : "day ", need, gain, apart);
        CHECK(night ? gain > 0.5 : std::fabs(gain) < 0.02);
        CHECK(std::fabs(apart) <= 0.1);
    }
}

// TST-06: on a film change the viewfinder crossfades; the images in between lie between the two films.
TEST(viewfinder_frame_crossfade_between_films) {
    constexpr int W = 128, H = 128;
    nlg::preview::PreviewTables warm, bw;
    std::string skip;
    if (!load_set("warm400_neutral", warm, skip) || !load_set("bwneutral400_baryt", bw, skip)) SKIP(skip);
    Harness hs(W, H);
    if (!hs.skip.empty()) SKIP(hs.skip);
    CameraBuffer cam(W, H, quadrant_pattern(kPastel, W, H));
    CHECK(cam.buffer != nullptr);
    if (!cam.buffer) return;
    std::string err;
    std::vector<uint8_t> img;
    CHECK_MSG(hs.vf->set_film(&warm, err), err);
    CHECK_MSG(hs.settle(cam, kPastel, img, err), err);
    const Quads a = quads_of(img, W, H);
    CHECK_MSG(hs.vf->set_film(&bw, err), err);
    std::vector<Quads> between;  // displayed images with the previous film laid over the new one
    uint64_t fades = hs.vf->stats().crossfade_frames;
    for (int i = 0; i < 10; ++i) {
        bool shown = false;
        CHECK_MSG(hs.frame(cam, img, shown, err), err);
        if (!shown) continue;
        const uint64_t now = hs.vf->stats().crossfade_frames;
        if (now == fades) break;  // crossfade over
        between.push_back(quads_of(img, W, H));
        fades = now;
    }
    CHECK_MSG(hs.settle(cam, kPastel, img, err), err);
    const Quads b = quads_of(img, W, H);
    std::printf("    %zu crossfade frames\n", between.size());
    CHECK(!between.empty());
    bool mixed = false;  // at least one frame is neither film
    for (const Quads& q : between)
        for (int i = 0; i < 4; ++i)
            for (int k = 0; k < 3; ++k) {
                const double lo = std::min(a[i][k], b[i][k]), hi = std::max(a[i][k], b[i][k]), v = q[i][k];
                CHECK_MSG(v >= lo - 2.0 && v <= hi + 2.0, "crossfade outside the two films, quadrant " + std::to_string(i));
                if (hi - lo > 20.0 && v > lo + 3.0 && v < hi - 3.0) mixed = true;
            }
    CHECK_MSG(mixed, "no crossfade frame lies strictly between the two films");
}

namespace {

// Box mean over f × f pixels (RGB floats); w and h multiples of f
std::vector<float> box_down(const std::vector<float>& rgb, int w, int h, int f) {
    const int ow = w / f, oh = h / f;
    std::vector<float> out(size_t(ow) * oh * 3, 0.0f);
    for (int y = 0; y < h; ++y)
        for (int x = 0; x < w; ++x)
            for (int c = 0; c < 3; ++c)
                out[(size_t(y / f) * ow + x / f) * 3 + c] += rgb[(size_t(y) * w + x) * 3 + c] / float(f * f);
    return out;
}

// ViewBokeh (viewfinder bokeh prepass, vfbokeh_*.frag) on a scene image of w × h into an offscreen target, read back
bool view_bokeh(const nlg::vk::Context& ctx, const std::vector<float>& rgb, uint32_t w, uint32_t h, float um,
                const nlg::preview::ViewBokehParams& p, std::vector<float>& out, std::string& err) {
    const VkImageUsageFlags usage =
        VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
    nlg::vk::Image scene, target;
    nlg::vk::Buffer rb;
    std::vector<uint16_t> px(size_t(w) * h * 4);
    for (size_t i = 0; i < size_t(w) * h; ++i)
        for (int c = 0; c < 4; ++c) px[i * 4 + c] = nlg::preview::float_to_half(c < 3 ? rgb[i * 3 + c] : 1.0f);
    bool ok = nlg::vk::create_image(ctx, nlg::vk::ImageKind::Tex2D, VK_FORMAT_R16G16B16A16_SFLOAT, w, h, 1, usage, scene, err) &&
              nlg::vk::create_image(ctx, nlg::vk::ImageKind::Tex2D, VK_FORMAT_R16G16B16A16_SFLOAT, w, h, 1, usage, target, err) &&
              nlg::vk::upload_image(ctx, scene, px.data(), px.size() * 2, err) &&
              nlg::vk::create_host_buffer(ctx, px.size() * 2, VK_BUFFER_USAGE_TRANSFER_DST_BIT, rb, err, true);
    if (ok) {
        nlg::preview::ViewBokeh vb(ctx);
        ok = vb.prepare(w, h, um, p, scene.view, target.view, err);
        if (ok && !vb.active()) ok = (err = "viewfinder bokeh not active", false);
        nlg::vk::OneShot job(ctx);
        VkCommandBuffer cmd = ok ? job.begin(err) : VK_NULL_HANDLE;
        const float push[8] = {1, 0, 0, 0, 0, 1, 0, 0};  // output → camera buffer: identity
        ok = cmd && vb.record(cmd, push, err);
        if (ok) {
            nlg::vk::transition(cmd, target.image, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
            VkBufferImageCopy region{};
            region.imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
            region.imageExtent = {w, h, 1};
            vkCmdCopyImageToBuffer(cmd, target.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, rb.buffer, 1, &region);
            ok = job.submit_and_wait(err);
        }
        if (ok) {
            nlg::vk::invalidate_for_host(ctx, rb);
            const auto* o = static_cast<const uint16_t*>(rb.mapped);
            out.resize(size_t(w) * h * 3);
            for (size_t i = 0; i < size_t(w) * h; ++i)
                for (int c = 0; c < 3; ++c) out[i * 3 + c] = nlg::preview::half_to_float(o[i * 4 + c]);
        }
    }
    nlg::vk::destroy_buffer(ctx, rb);
    nlg::vk::destroy_image(ctx, scene);
    nlg::vk::destroy_image(ctx, target);
    return ok;
}

}  // namespace

// TST-07: the viewfinder bokeh (ViewBokeh, layers at reduced resolution) matches the photo bokeh (CPU) of the same
// scene and depth, downscaled to the viewfinder size: grid of highlights, near at the left, far at the right, focus at
// three quarters of the width. The viewfinder bokeh is an approximation; the tolerances come from one measurement on the emulator.
TEST(viewfinder_bokeh_matches_photo_bokeh) {
    constexpr int w = 1200, h = 900, f = 4, vw = w / f, vh = h / f;
    constexpr int dw = 64, dh = 48;
    constexpr float um = 4.0f;
    std::vector<float> scene(size_t(w) * h * 3);
    for (int y = 0; y < h; ++y)
        for (int x = 0; x < w; ++x)
            for (int c = 0; c < 3; ++c)  // highlights on a grid, so the discs are visible
                scene[(size_t(y) * w + x) * 3 + c] = ((x / 37 + y / 29) % 7 == 0 ? 4.0f : 0.1f) + 0.05f * float(c);
    std::vector<float> depth(size_t(dw) * dh);  // 1 = near (left) … 0 = far (right)
    for (int y = 0; y < dh; ++y)
        for (int x = 0; x < dw; ++x) depth[size_t(y) * dw + x] = 1.0f - float(x) / float(dw - 1);
    const std::string path = std::string(kRoot) + "vf_bokeh_grid.depth";
    {
        std::ofstream file(path, std::ios::binary);
        const uint16_t w16 = dw, h16 = dh, version = 1;
        const uint8_t kind = 1;
        file.write("NLGD", 4);
        file.write(reinterpret_cast<const char*>(&version), 2);
        file.write(reinterpret_cast<const char*>(&w16), 2);
        file.write(reinterpret_cast<const char*>(&h16), 2);
        file.write(reinterpret_cast<const char*>(&kind), 1);
        for (float d : depth) {
            const uint16_t half = nlg::preview::float_to_half(d);
            file.write(reinterpret_cast<const char*>(&half), 2);
        }
    }
    nlg::develop::BokehOptions o;
    o.on = true;
    o.depth_path = path;
    o.f_number = 2.8f;
    o.focal_mm = 50.0f;
    o.focus_x = 0.75f;
    o.focus_y = 0.5f;
    o.blades = 6;
    o.roundness = 0.6f;
    std::string err;
    std::vector<float> photo = scene;
    CHECK_MSG(nlg::develop::apply_bokeh(photo, w, h, 1, um, o, err), err);  // CPU
    nlg::vk::Context ctx;
    CHECK_MSG(nlg::vk::create_context(ctx, err), err);
    nlg::preview::ViewBokehParams p;
    p.on = true;
    p.depth = depth;
    p.depth_w = dw;
    p.depth_h = dh;
    p.focus_u = o.focus_x;
    p.focus_v = o.focus_y;
    p.f_number = o.f_number;
    p.focal_mm = o.focal_mm;
    p.near_m = o.near_m;
    p.blades = o.blades;
    p.roundness = o.roundness;
    p.generation = 1;
    std::vector<float> view;
    CHECK_MSG(view_bokeh(ctx, box_down(scene, w, h, f), vw, vh, um * f, p, view, err), err);
    nlg::vk::destroy_context(ctx);
    const std::vector<float> want = box_down(photo, w, h, f), sharp = box_down(scene, w, h, f);
    if (view.size() != want.size()) return;
    // Relative deviation per value (highlights are bright, background dark), over the image and in the band in focus
    double sum = 0.0, band = 0.0, blur = 0.0;
    size_t n = 0, nb = 0;
    for (int y = 0; y < vh; ++y)
        for (int x = 0; x < vw; ++x)
            for (int c = 0; c < 3; ++c) {
                const size_t i = (size_t(y) * vw + x) * 3 + c;
                const double d = std::fabs(double(view[i]) - want[i]) / (std::fabs(double(want[i])) + 0.02);
                sum += d;
                ++n;
                if (std::abs(x - int(o.focus_x * vw)) < vw / 40) {  // focus point ± 2.5 %
                    band += d;
                    ++nb;
                }
                blur += std::fabs(double(want[i]) - sharp[i]) / (std::fabs(double(sharp[i])) + 0.02);
            }
    std::printf("    mean deviation %.4f, in the band in focus %.4f (photo bokeh against sharp: %.4f)\n", sum / n,
                band / nb, blur / n);
    CHECK_MSG(blur / n > 0.3, "the photo bokeh hardly blurs: the test does not cover the layers");
    // Emulator 2026-12-11: mean 0.19, band 0.035; with the depth inverted in vfbokeh_prep.frag 0.88 and 1.65
    CHECK_MSG(sum / n <= 0.25, "viewfinder bokeh differs from the photo bokeh");
    CHECK_MSG(band / nb <= 0.06, "band in focus differs");
}
