// Exposure of the camera frames in the viewfinder (docs/22 §6): assignment per sensor timestamp.
#include "nlg_test.h"
#include "viewfinder/metering.h"

using namespace nlg::viewfinder;

// Exposures per timestamp: exactly matching, otherwise the newest older one; the same message twice replaces the first.
TEST(exposure_log_exact_fallback_and_replace) {
    ExposureLog log;
    bool exact = true;
    CHECK(log.find(100, exact).exposure == 0.0 && !exact);
    log.add({100, 0.01, 0.0});
    log.add({133, 0.02, -1.0});
    log.add({166, 0.0, 0.0});  // without exposure: discarded
    CHECK(log.size() == 2);
    FrameExposure f = log.find(133, exact);
    CHECK(exact && f.exposure == 0.02 && f.comp_ev == -1.0);
    f = log.find(150, exact);  // image before its data: newest older one, not exact
    CHECK(!exact && f.ts == 133);
    f = log.find(50, exact);  // older than everything: the newest
    CHECK(!exact && f.ts == 133);
    log.add({133, 0.03, -1.0});  // later complete result replaces the early message
    CHECK(log.size() == 2 && log.find(133, exact).exposure == 0.03 && exact);
    for (int i = 0; i < 40; ++i) log.add({1000 + i, 0.01, 0.0});
    CHECK(log.size() == ExposureLog::kSize);
    CHECK(log.find(1039, exact).ts == 1039 && exact);
    log.find(100, exact);
    CHECK(!exact);  // long since displaced
}

// Global lift: first measurement immediately, only brighten, limited, then smoothed; without a measurement it stays.
TEST(display_lift_target_clamp_and_smoothing) {
    DisplayLift l;
    CHECK(l.update(DisplayLift::kTarget / 4.0, 0.0) == 2.0);  // 2 EV too dark: immediately +2
    CHECK(l.update(0.0, 0.1) == 2.0);                         // no measurement: stays
    // brighter than the target: do not darken, but glide toward 0
    const double a = l.update(DisplayLift::kTarget * 2.0, DisplayLift::kTauS);
    CHECK(a > 0.0 && a < 1.0);
    for (int i = 0; i < 50; ++i) l.update(DisplayLift::kTarget * 2.0, 0.1);
    CHECK(l.ev() >= 0.0 && l.ev() < 1e-3);
    DisplayLift d;
    CHECK(d.update(1e-6, 0.0) == DisplayLift::kMaxEv);  // very dark: at most kMaxEv
    CHECK(d.need() > DisplayLift::kMaxEv);              // need unsmoothed and unlimited
    d.reset();
    CHECK(d.ev() == 0.0 && d.need() == 0.0);
}

// Lift in the viewfinder at most kMaxShownEv plus brightening of the camera; HDR underexposure does not change it.
TEST(display_lift_shown_limit) {
    DisplayLift l;
    l.update(DisplayLift::kTarget / 32.0, 0.0);  // 5 EV too dark
    CHECK(l.ev() == 5.0);                        // photo: full lift
    CHECK(l.shown(0.0) == DisplayLift::kMaxShownEv);
    CHECK(l.shown(-1.0) == DisplayLift::kMaxShownEv);  // HDR: same brightness
    CHECK(l.shown(-3.0) == DisplayLift::kMaxShownEv);
    CHECK(l.shown(2.0) == DisplayLift::kMaxShownEv + 2.0);  // camera 2 EV brighter
    DisplayLift b;
    b.update(DisplayLift::kTarget / 2.0, 0.0);  // 1 EV too dark: below the limit
    CHECK(b.shown(-3.0) == 1.0);
    CHECK(b.need() == 1.0);
}

// Retry after an error: at once until the first error, then only after the interval; reset() allows it at once.
TEST(retry_waits_for_interval_after_failure) {
    Retry r(1000);
    CHECK(r.due(0) && r.due(-5));
    r.failed(500);
    CHECK(!r.due(500) && !r.due(1499));
    CHECK(r.due(1500) && r.due(9000));
    r.failed(9000);
    CHECK(!r.due(9999));
    r.reset();
    CHECK(r.due(9001));
}

// Meter error in the viewfinder: the lift starts again (no frozen brightening, need 0 = no brightening via the camera)
// and the next meter value counts at once.
TEST(display_lift_reset_after_meter_failure) {
    DisplayLift l;
    l.update(DisplayLift::kTarget / 8.0, 0.0);
    CHECK(l.ev() == 3.0 && l.need() == 3.0);
    l.reset();
    CHECK(l.ev() == 0.0 && l.need() == 0.0 && l.shown(0.0) == 0.0);
    CHECK(l.update(DisplayLift::kTarget / 2.0, 0.1) == 1.0);  // first value after the reset: immediately, not smoothed
}
