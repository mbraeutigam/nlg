// Diagnostics of stutters in the viewfinder (docs/38 §13): line and throttling, phases of the development.
#include "nlg_test.h"

#include <chrono>
#include <thread>

#include "util/activity.h"
#include "viewfinder/frame_diag.h"

using namespace nlg;

TEST(frame_diag_describes_all_causes) {
    viewfinder::GapInfo g;
    g.gap_ms = 183.4;
    g.frame_ms = 12.3;
    g.camera_gap_ms = 166.7;
    g.develop = activity::kRaw | activity::kFilmGpu;
    g.events = viewfinder::kEvSwapchain | viewfinder::kEvCrossfade | viewfinder::kEvNewExtras;
    g.requests = 2;
    g.dropped = 4;
    const std::string s = viewfinder::describe_gap(g);
    CHECK_MSG(s.find("gap 183 ms") != std::string::npos, s);
    CHECK_MSG(s.find("development RAW film GPU") != std::string::npos, s);
    CHECK_MSG(s.find("swapchain rebuilt") != std::string::npos, s);
    CHECK_MSG(s.find("prepasses rebuilt") != std::string::npos, s);
    CHECK_MSG(s.find("crossfade") != std::string::npos, s);
    CHECK_MSG(s.find("repeating request swapped ×2") != std::string::npos, s);
    CHECK_MSG(s.find("camera images dropped 4") != std::string::npos, s);
    CHECK_MSG(s.find("pipeline") == std::string::npos, s);

    viewfinder::GapInfo quiet;
    quiet.gap_ms = 60.0;
    const std::string q = viewfinder::describe_gap(quiet);
    CHECK_MSG(q.find("no development") != std::string::npos, q);
    CHECK_MSG(q.find("swapped") == std::string::npos, q);
}

TEST(frame_diag_throttles_per_second) {
    viewfinder::GapThrottle t;
    int allowed = 0;
    for (int i = 0; i < 10; ++i) allowed += t.allow(int64_t(i) * 50'000'000) ? 1 : 0;  // 10 stutters in 0.5 s
    CHECK(allowed == viewfinder::kGapLogPerS);
    CHECK(t.take_suppressed() == 10 - viewfinder::kGapLogPerS);
    CHECK(t.take_suppressed() == 0);
    CHECK(t.allow(int64_t(1'100'000'000)));  // new second
}

TEST(activity_phases_stick_until_taken) {
    activity::take_seen();
    const uint64_t started = activity::develop_started();
    {
        activity::DevelopScope d;
        CHECK(activity::developing() == 1);
        CHECK(activity::develop_started() == started + 1);
        activity::PhaseScope raw(activity::kRaw, "test.raw");
        CHECK(activity::phases_now() == activity::kRaw);
    }
    CHECK(activity::developing() == 0);
    CHECK(activity::phases_now() == 0);
    CHECK(activity::take_seen() == activity::kRaw);  // ran since the last pickup
    CHECK(activity::take_seen() == 0);
}

// Uploading the scene as its own phase (docs/38 §13): a stutter during this time was previously called "no development"
TEST(activity_upload_phase_is_named) {
    activity::take_seen();
    {
        activity::PhaseScope up(activity::kUpload, "test.upload");
        CHECK(activity::phases_now() == activity::kUpload);
    }
    viewfinder::GapInfo g;
    g.gap_ms = 110.0;
    g.develop = activity::take_seen();
    CHECK(g.develop == activity::kUpload);
    const std::string s = viewfinder::describe_gap(g);
    CHECK_MSG(s.find("development upload") != std::string::npos, s);
}

// Camera at 30 fps; the viewfinder needs frame_ms per image and always fetches the newest camera image with acquireLatestImage.
static viewfinder::PaceMeter run_pace(double frame_ms, double seconds) {
    viewfinder::PaceMeter p;
    const double interval = 1000.0 / 30.0;
    int64_t last_cam = -1;
    for (double t = 0.0; t < seconds * 1000.0; t += frame_ms) {
        const int64_t cam = int64_t(t / interval);  // newest camera image at the start of this frame
        if (cam == last_cam) continue;
        last_cam = cam;
        p.camera_frame(int64_t(double(cam) * interval * 1e6));
        p.presented(int64_t((t + frame_ms) * 1e6));
    }
    return p;
}

// On the Pixel (2026-11-21, L1): 40 ms per image at 33.3 ms camera interval, 27.6 fps; no image over 1.5 intervals
TEST(pace_detects_forty_ms_frames_at_thirty_fps) {
    const auto p = run_pace(40.0, 3.0);
    CHECK_MSG(std::abs(p.camera_ms() - 33.3) < 1.0, std::to_string(p.camera_ms()));
    CHECK_MSG(std::abs(p.present_ms() - 40.0) < 2.0, std::to_string(p.present_ms()));
    CHECK(p.slow());
}

// Normal operation: 33–34 ms per image at 33.3 ms stays in time
TEST(pace_keeps_normal_thirty_fps) {
    CHECK(!run_pace(33.3, 3.0).slow());
    CHECK(!run_pace(34.0, 3.0).slow());
    CHECK(!run_pace(20.0, 3.0).slow());  // faster than the camera: each camera image once
}

// Pixel, round 3: the camera itself skips sensor images (backlog), intervals of 33 and 67 ms are delivered,
// on average 37 ms; the viewfinder needs 37 ms per image. With the mean as the camera interval the ratio was 1.0.
TEST(pace_detects_camera_side_drops) {
    viewfinder::PaceMeter p;
    const double pattern[] = {33.3, 33.3, 33.3, 33.3, 33.3, 33.3, 33.3, 66.7, 33.3, 33.3};  // mean ≈ 36.7 ms
    double ts = 0.0, shown = 0.0;
    for (int i = 0; i < 200; ++i) {
        ts += pattern[i % 10];
        shown += 37.0;
        p.camera_frame(int64_t(ts * 1e6));
        p.presented(int64_t(shown * 1e6));
    }
    CHECK_MSG(std::abs(p.camera_ms() - 33.3) < 1.0, std::to_string(p.camera_ms()));
    CHECK(p.slow());
}

// Low light: camera uniformly 66.7 ms (15 fps), viewfinder 67 ms per image – in time
TEST(pace_keeps_slow_camera_rate) {
    viewfinder::PaceMeter p;
    for (int i = 1; i <= 100; ++i) {
        p.camera_frame(int64_t(i * 66.7 * 1e6));
        p.presented(int64_t(i * 67.0 * 1e6));
    }
    CHECK_MSG(std::abs(p.camera_ms() - 66.7) < 1.0, std::to_string(p.camera_ms()));
    CHECK(!p.slow());
}

// Emulator (2026-11-21): idle frame rate 30 → 15 fps. The repeating request is swapped (counter 1 → 2), the camera still delivers
// 5 × 33.3 ms, then uniformly 66.7 ms; the viewfinder (about 21 ms per image) shows each camera image 20 ms later.
// Counts the images that count as late after the swap.
static int late_after_rate_switch(bool report_requests) {
    viewfinder::PaceMeter p;
    double ts = 0.0, last_shown = -1.0;
    int late = 0;
    for (int i = 0; i < 160; ++i) {
        const bool after = i >= 60;  // swap after 2 s
        ts += (after && i >= 65) ? 66.7 : 33.3;
        p.camera_frame(int64_t(ts * 1e6), report_requests ? (after ? 2 : 1) : 0);
        const double shown = ts + 20.0;
        p.presented(int64_t(shown * 1e6));
        if (after && last_shown >= 0.0 && p.late(shown - last_shown, 1000.0 / 30.0)) ++late;
        last_shown = shown;
    }
    return late;
}

TEST(pace_ignores_camera_rate_switch) {
    // Without knowledge of the swap: a window with quantile 33.3 ms and viewfinder 50–60 ms counts as too slow, in addition the intervals
    // of 66.7 ms over 1.5 × 33.3 ms – for over a second every image late (the old bug)
    CHECK_MSG(late_after_rate_switch(false) >= 10, std::to_string(late_after_rate_switch(false)));
    // With the counter of the repeating request: no image late
    CHECK_MSG(late_after_rate_switch(true) == 0, std::to_string(late_after_rate_switch(true)));
}

// Also the reverse path 15 → 30 fps after a touch: no image late
TEST(pace_ignores_camera_rate_switch_up) {
    viewfinder::PaceMeter p;
    double ts = 0.0;
    int late = 0;
    for (int i = 0; i < 120; ++i) {
        const bool after = i >= 40;
        ts += (after && i >= 43) ? 33.3 : 66.7;
        p.camera_frame(int64_t(ts * 1e6), after ? 2 : 1);
        p.presented(int64_t((ts + 20.0) * 1e6));
        if (after && p.late(i == 43 ? 66.7 : 33.3, 0.0)) ++late;
    }
    CHECK_MSG(late == 0, std::to_string(late));
    CHECK_MSG(std::abs(p.camera_ms() - 33.3) < 1.0, std::to_string(p.camera_ms()));
    CHECK(!p.slow());
}

// Emulator (2026-11-21) at 15 fps, measured: interval of the sensor timestamps and interval of the frame() calls in ms.
// The viewfinder shows each camera image, but needs only 21 ms per image.
static const double kEmuPairs[][2] = {
    {66.67, 144.46}, {98.12, 21.11}, {66.67, 79.15}, {66.67, 55.75}, {66.67, 123.63}, {80.27, 31.58},
    {66.67, 65.43},  {66.67, 115.87}, {66.67, 24.73}, {66.67, 71.25}, {66.67, 70.42}, {66.67, 43.61},
    {66.67, 79.11},  {66.67, 99.99}, {66.67, 22.35}, {66.67, 63.32}, {66.67, 84.37}, {66.67, 48.48},
    {66.67, 86.66},  {66.67, 60.94}, {66.67, 60.49}, {66.67, 70.13}, {66.67, 110.01}, {66.67, 29.30},
    {66.67, 47.76},  {66.67, 65.18}, {66.67, 86.52}, {66.67, 51.94}, {66.67, 62.81}, {66.67, 65.32},
};

static int late_on_emulator_jitter(double frame_ms) {
    viewfinder::PaceMeter p;
    double ts = 0.0, shown = 0.0;
    int late = 0;
    for (int i = 0; i < 150; ++i) {
        const auto& d = kEmuPairs[i % 30];
        ts += d[0];
        shown += d[1];
        p.camera_frame(int64_t(ts * 1e6), 1);
        p.presented(int64_t(shown * 1e6), frame_ms);
        if (i >= 30 && p.late(d[1], 0.0)) ++late;
    }
    return late;
}

TEST(pace_ignores_emulator_delivery_jitter) {
    // Without frame time (old rule): intervals over 100 ms count as late
    CHECK_MSG(late_on_emulator_jitter(-1.0) > 0, std::to_string(late_on_emulator_jitter(-1.0)));
    // Viewfinder with 21 ms per image at 66.7 ms interval is not the bottleneck
    CHECK_MSG(late_on_emulator_jitter(21.0) == 0, std::to_string(late_on_emulator_jitter(21.0)));
}

// Pixel case with frame time: 33/67 ms delivered, viewfinder 37 ms per image and just as long in frame() – too slow
TEST(pace_detects_camera_side_drops_with_frame_time) {
    viewfinder::PaceMeter p;
    const double pattern[] = {33.3, 33.3, 33.3, 33.3, 33.3, 33.3, 33.3, 66.7, 33.3, 33.3};
    double ts = 0.0, shown = 0.0;
    for (int i = 0; i < 200; ++i) {
        ts += pattern[i % 10];
        shown += 37.0;
        p.camera_frame(int64_t(ts * 1e6), 1);
        p.presented(int64_t(shown * 1e6), 36.0);
    }
    CHECK(p.slow());
    CHECK(p.late(37.0, 0.0));
}

// Low light with frame time: camera 66.7 ms, viewfinder 67 ms per image and 60 ms in frame() – not too slow
TEST(pace_keeps_slow_camera_rate_with_frame_time) {
    viewfinder::PaceMeter p;
    for (int i = 1; i <= 100; ++i) {
        p.camera_frame(int64_t(i * 66.7 * 1e6), 1);
        p.presented(int64_t(i * 67.0 * 1e6), 60.0);
    }
    CHECK(!p.slow());
    CHECK(!p.late(67.0, 0.0));
}

// The same repeating request stays: the Pixel case (33/67 ms delivered, viewfinder 37 ms) still counts every image as late
TEST(pace_late_follows_slow_window) {
    viewfinder::PaceMeter p;
    const double pattern[] = {33.3, 33.3, 33.3, 33.3, 33.3, 33.3, 33.3, 66.7, 33.3, 33.3};
    double ts = 0.0, shown = 0.0;
    for (int i = 0; i < 200; ++i) {
        ts += pattern[i % 10];
        shown += 37.0;
        p.camera_frame(int64_t(ts * 1e6), 1);
        p.presented(int64_t(shown * 1e6));
    }
    CHECK(p.slow());
    CHECK(p.late(37.0, 0.0));
}

// Round 3: if the viewfinder already had an image since the last job, the next one goes immediately
TEST(activity_yield_skips_when_the_viewfinder_had_its_turn) {
    activity::viewfinder_presented();
    uint64_t seen = activity::viewfinder_presents();
    activity::viewfinder_presented();  // viewfinder image during the last job
    auto t0 = std::chrono::steady_clock::now();
    CHECK(!activity::yield_to_viewfinder(20'000'000, seen));
    double ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
    CHECK_MSG(ms < 5.0, std::to_string(ms));
    CHECK(seen == activity::viewfinder_presents());
    // no image since: wait (here until the deadline)
    t0 = std::chrono::steady_clock::now();
    CHECK(activity::yield_to_viewfinder(20'000'000, seen));
    ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
    CHECK_MSG(ms >= 15.0, std::to_string(ms));
}

TEST(activity_yield_waits_for_the_next_viewfinder_frame) {
    activity::viewfinder_presented();
    CHECK(activity::viewfinder_active());
    // Without a new image: at most until the deadline
    uint64_t seen = activity::viewfinder_presents();
    auto t0 = std::chrono::steady_clock::now();
    CHECK(activity::yield_to_viewfinder(20'000'000, seen));
    const double waited = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
    CHECK_MSG(waited >= 15.0 && waited < 500.0, std::to_string(waited));
    // A new image ends the waiting earlier
    std::thread vf([] {
        std::this_thread::sleep_for(std::chrono::milliseconds(10));
        activity::viewfinder_presented();
    });
    seen = activity::viewfinder_presents();
    t0 = std::chrono::steady_clock::now();
    CHECK(activity::yield_to_viewfinder(2'000'000'000, seen));
    const double early = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
    vf.join();
    CHECK_MSG(early < 1000.0, std::to_string(early));
}
