// Image geometry of the viewfinder: rotation, mirroring, centered crop.
#include <cmath>

#include "nlg_test.h"
#include "viewfinder/transform.h"
#include "viewfinder/viewfinder.h"
#include "vk/context.h"

using nlg::viewfinder::apply;
using nlg::viewfinder::fill_transform;
using nlg::viewfinder::Geometry;

namespace {
bool near(std::array<float, 2> p, float u, float v) { return std::fabs(p[0] - u) < 1e-5f && std::fabs(p[1] - v) < 1e-5f; }
}  // namespace

TEST(identity_when_aspect_matches) {
    Geometry g{1920, 1080, 1920, 1080, 0, false};
    auto m = fill_transform(g);
    CHECK(near(apply(m, 0, 0), 0, 0));
    CHECK(near(apply(m, 1, 1), 1, 1));
    CHECK(near(apply(m, 0.5f, 0.5f), 0.5f, 0.5f));
}

TEST(rotation_90_maps_corners) {
    // Landscape buffer, portrait area with matching aspect ratio: no crop.
    Geometry g{1600, 1200, 1200, 1600, 90, false};
    auto m = fill_transform(g);
    // Clockwise rotation: the top left of the display comes from the bottom left of the buffer.
    CHECK(near(apply(m, 0, 0), 0, 1));
    CHECK(near(apply(m, 1, 0), 0, 0));
    CHECK(near(apply(m, 0, 1), 1, 1));
    CHECK(near(apply(m, 1, 1), 1, 0));
}

TEST(rotation_270_and_180) {
    Geometry g{1600, 1200, 1200, 1600, 270, false};
    auto m = fill_transform(g);
    CHECK(near(apply(m, 0, 0), 1, 0));
    CHECK(near(apply(m, 1, 1), 0, 1));
    Geometry h{1600, 1200, 1600, 1200, 180, false};
    auto n = fill_transform(h);
    CHECK(near(apply(n, 0, 0), 1, 1));
    CHECK(near(apply(n, 1, 1), 0, 0));
}

TEST(center_crop_keeps_aspect) {
    // 4:3 buffer (upright 3:4) on a tall portrait area 1080×2400: cropped left and right.
    Geometry g{1440, 1080, 1080, 2400, 90, false};
    auto m = fill_transform(g);
    const auto a = apply(m, 0, 0), b = apply(m, 1, 1);
    // The height of the area shows the full buffer width (u), the width only part of the buffer height (v):
    // visible (1440·1080)/(1080·2400) = 0.6
    CHECK(std::fabs(std::fabs(b[0] - a[0]) - 1.0f) < 1e-5f);
    CHECK(std::fabs(std::fabs(a[1] - b[1]) - 0.6f) < 1e-4f);
    CHECK(near(apply(m, 0.5f, 0.5f), 0.5f, 0.5f));
}

TEST(mirror_flips_horizontally_after_rotation) {
    Geometry g{1600, 1200, 1200, 1600, 270, true};
    auto m = fill_transform(g);
    Geometry plain = g;
    plain.mirror = false;
    auto n = fill_transform(plain);
    CHECK(near(apply(m, 0, 0), apply(n, 1, 0)[0], apply(n, 1, 0)[1]));
}

// VF-02: after VK_ERROR_DEVICE_LOST frame() returns kDeviceLost at once, without Vulkan calls (no surface needed).
TEST(viewfinder_lost_device_fails_fast) {
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    {
        nlg::viewfinder::Viewfinder vf(ctx);
        ctx.lost = true;
        for (int i = 0; i < 3; ++i) {
            std::string e;
            CHECK(!vf.frame(nullptr, 0, e));
            CHECK_MSG(e == nlg::viewfinder::kDeviceLost, e);
        }
        CHECK(vf.stats().last_error == nlg::viewfinder::kDeviceLost);
        CHECK(vf.stats().dropped == 3);
        ctx.lost = false;
    }
    nlg::vk::destroy_context(ctx);
}
