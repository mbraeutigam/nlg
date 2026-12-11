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
#include "film/film_extras.h"
#include "film/film_pass.h"
#include "film/tables.h"
#include "nlg_test.h"
#include "test_sets.h"
#include "viewfinder/viewfinder.h"
#include "vk/context.h"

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

