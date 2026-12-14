// Longer exposure of a plate in low light (controls collodion.auto_exposure, sequence.auto_exposure): measurement of the
// missing light and its factor like lab/nlglab/effects/plate.py, the same value in preview image, region and development.
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <fstream>
#include <string>
#include <vector>

#include "develop/develop.h"
#include "develop/plate_light.h"
#include "nlg_test.h"
#include "viewfinder/metering.h"
#include "vk/context.h"

using namespace nlg::develop;
using nlg::preview::FilmSettings;
using nlg::preview::plate_auto_exposure;
using nlg::preview::plate_weights;

// The numbers come from the lab (effects.plate.dim_ev on the same synthetic scene), for the whole image and for zoom 2
TEST(plate_light_matches_lab) {
    constexpr int W = 300, H = 200;
    std::vector<float> xyz(size_t(W) * H * 3);
    for (int y = 0; y < H; ++y)
        for (int x = 0; x < W; ++x) {
            float* p = &xyz[(size_t(y) * W + x) * 3];
            p[0] = 0.05f + 0.0004f * float(x);
            p[1] = 0.04f + 0.0005f * float(y);
            p[2] = 0.01f + 0.0001f * float(x + y);
        }
    const struct { double crop, ev[3]; } cases[] = {{1.0, {4.251150, 3.750573, 3.263932}},
                                                    {2.0, {4.233946, 3.698215, 2.938135}}};
    const float ortho[3] = {0.0f, 0.35f, 1.0f};
    for (const auto& c : cases) {
        const LightGrid g = light_grid(xyz, W, H, c.crop);
        for (int i = 0; i < 3; ++i) {
            const double ev = plate_dim_ev(g, plate_weights(ortho[i]));
            CHECK_MSG(std::fabs(ev - c.ev[i]) < 2e-3, "crop " + std::to_string(c.crop) + ": " + std::to_string(ev));
        }
    }
    CHECK(plate_dim_ev({}, plate_weights(0.0f)) == 0.0);
    CHECK(light_grid({}, 0, 0, 1.0).rgb.empty());
}

// Only longer, with a soft start and a limit; day, control off and a broken value: factor 1
TEST(plate_auto_exposure_limits) {
    for (float dim : {-5.0f, 0.0f, 1.5f, NAN}) CHECK(plate_auto_exposure(1.0f, dim) == 1.0f);
    CHECK(plate_auto_exposure(0.0f, 9.0f) == 1.0f);
    CHECK(std::fabs(std::log2(plate_auto_exposure(1.0f, 2.3f)) - 1.0f) < 1e-5f);
    CHECK(std::fabs(std::log2(plate_auto_exposure(0.5f, 2.3f)) - 0.5f) < 1e-5f);
    CHECK(std::fabs(std::log2(plate_auto_exposure(1.0f, 20.0f)) - float(nlg::preview::kDimMaxEv)) < 1e-5f);
}

// One module uses the measurement: the first single emulsion in the order of the hook exposure.light
TEST(plate_use_of_the_settings) {
    FilmSettings s{};
    CHECK(!plate_use(s).on);
    s.sequence_interval_s = 1.0f;
    s.sequence_kind = 4.0f;
    CHECK(!plate_use(s).on);
    s.sequence_auto_exposure = 1.0f;
    CHECK(plate_use(s).on && plate_use(s).sequence);
    s.sequence_kind = 3.0f;
    CHECK(!plate_use(s).on);
    s.sequence_kind = 4.0f;
    s.collodion_amount = 1.0f;  // the plate comes first, its control is off
    CHECK(!plate_use(s).on);
    s.collodion_auto_exposure = 0.7f;
    CHECK(plate_use(s).on && !plate_use(s).sequence);
}

// Viewfinder: the scene gets 3 EV darker. The lift follows smoothly, the photo has the full lift at once; the plate is
// therefore missing no more light than before and its exposure stays, instead of rising and falling again.
TEST(plate_dim_steady_while_the_lift_follows) {
    using nlg::viewfinder::DisplayLift;
    using nlg::viewfinder::PlateDim;
    DisplayLift lift;
    PlateDim dim;
    const std::vector<float> base{0.36f, 0.14f, 0.03f};  // warm light, one cell
    auto frame = [&](float f, double comp_ev) {
        LightGrid g{{base[0] * f, base[1] * f, base[2] * f}, 1, 1};
        const double y = 0.2126 * g.rgb[0] + 0.7152 * g.rgb[1] + 0.0722 * g.rgb[2];
        lift.update(y * std::exp2(-comp_ev), 1.0 / 30.0);
        return dim.update(plate_dim_ev(g, plate_weights(0.35f)) - PlateDim::light_ev(comp_ev, lift.need()), 1.0 / 30.0);
    };
    const double start = frame(0.9f, 0.0);
    CHECK(start > nlg::preview::kDimStartEv);
    for (int i = 0; i < 60; ++i) CHECK(std::fabs(frame(0.9f / 8.0f, 0.0) - start) < 0.01);
    for (int i = 0; i < 60; ++i) CHECK(std::fabs(frame(0.9f, 3.0) - start) < 0.01);  // the camera exposes 3 EV brighter
    // Another color of the light: smooth, monotonic, settled after 2 s
    PlateDim d;
    CHECK(d.update(3.0, 0.0) == 3.0);
    double last = 3.0;
    for (int i = 0; i < 60; ++i) {
        const double v = d.update(0.5, 1.0 / 30.0);
        CHECK(v <= last && last - v < 0.3 && v >= 0.5);
        last = v;
    }
    CHECK(last < 0.51);
    CHECK(d.update(NAN, 0.1) == last);
    d.reset();
    CHECK(d.ev() == 0.0);
}

namespace {

// Mean of the green channel of rgba in linear light over the rectangle
double mean_light(const std::vector<uint8_t>& rgba, int w, int x0, int y0, int rw, int rh) {
    double sum = 0.0;
    for (int y = y0; y < y0 + rh; ++y)
        for (int x = x0; x < x0 + rw; ++x) {
            const double v = rgba[(size_t(y) * w + x) * 4 + 1] / 255.0;
            sum += v <= 0.04045 ? v / 12.92 : std::pow((v + 0.055) / 1.055, 2.4);
        }
    return sum / (double(rw) * rh);
}

}  // namespace

// The preview image, the region at full resolution and the development use the value of the whole scene: the same
// brightness. A bright scene keeps its pixels.
TEST(plate_light_same_in_preview_detail_and_photo) {
    const std::string data = "/data/local/tmp/nlg_data/", dng = data + "raw_ref/noisy_large/input.dng", packs = data + "packs";
    if (!std::ifstream(dng) || !std::ifstream(packs + "/index.json")) SKIP("test capture or pack is missing");
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err), err);
    {
        Developer dev;
        dev.use_context(&ctx);
        for (const bool night : {false, true}) {
            const ViewMeter view{night ? 0.18 / 6.0 : 0.18, 1.0, false};
            double gain[3] = {};
            for (const int max_size : {0, 1}) {  // preview sizes: the measured value must not depend on them
                DarkroomSession session(dev);
                CHECK_MSG(session.open(dng, max_size ? 1362 : 454, Meter::Center, err, view), err);
                CHECK_MSG(session.set_look(packs, "warm400", "neutral", 5500.0, {}, err), err);
                CHECK_MSG(session.open_detail(300, 200, err), err);
                FilmSettings off = session.defaults();
                off.halation = off.adjacency = off.bloom = off.lateral_ca = 0.0f;
                off.collodion_amount = 1.0f;
                off.collodion_ortho = 0.35f;
                off.collodion_edge = 0.0f;
                FilmSettings on = off;
                on.collodion_auto_exposure = 1.0f;
                const LightGrid g = light_grid(session.scene().xyz, session.scene().width, session.scene().height, 1.0);
                const double dim = plate_dim_ev(g, plate_weights(0.35f));
                std::vector<uint8_t> a, b;
                int ox = 0, oy = 0;
                CHECK_MSG(session.render(&off, true, nullptr, a, err) && session.render(&on, true, nullptr, b, err), err);
                const int w = session.width(), h = session.height();
                const double all = std::log2(mean_light(b, w, 0, 0, w, h) / mean_light(a, w, 0, 0, w, h));
                if (!night) CHECK(a == b);
                // Two regions of different content: the same factor as in the preview image at the same place
                double worst = 0.0;
                for (const int place : {0, 1}) {
                    const int x = place ? session.detail_width() - 300 : 0, y = place ? session.detail_height() - 200 : 0;
                    std::vector<uint8_t> da, db;
                    CHECK_MSG(session.render_detail(&off, x, y, da, ox, oy, err), err);
                    CHECK_MSG(session.render_detail(&on, x, y, db, ox, oy, err), err);
                    if (!night) CHECK(da == db);
                    const double k = double(w) / session.detail_width();
                    const int px = int(ox * k), py = int(oy * k), pw = int(300 * k), ph = int(200 * k);
                    const double detail = mean_light(db, 300, 0, 0, 300, 200), preview = mean_light(b, w, px, py, pw, ph);
                    worst = std::max(worst, std::fabs(std::log2(detail / preview)));
                }
                std::printf("    %s, %4d px: missing %.3f EV, output %+.2f EV, region against preview %.3f EV\n",
                            night ? "night" : "day  ", w, dim, all, worst);
                CHECK(worst <= 0.05);
                CHECK(night ? all > 0.5 : all == 0.0);
                gain[max_size] = dim;
                if (max_size) {
                    Request req;
                    req.dng_path = dng;
                    req.pack_dir = packs;
                    req.film = "warm400";
                    req.output = "neutral";
                    req.cct_k = 5500.0;
                    req.view_meter = view.value;
                    req.no_grain = true;
                    req.has_settings = true;
                    req.settings = on;
                    Result res;
                    CHECK_MSG(dev.develop(req, res, err), err);
                    CHECK(res.rgba.size() == b.size());
                    int most = 0;
                    for (size_t i = 0; i < std::min(res.rgba.size(), b.size()); ++i)
                        most = std::max(most, std::abs(int(res.rgba[i]) - b[i]));
                    std::printf("    development against the preview image of the same size: at most %d steps\n", most);
                    CHECK(most <= 2);
                }
            }
            CHECK(std::fabs(gain[0] - gain[1]) <= 0.05);
        }
    }
    nlg::vk::destroy_context(ctx);
}
