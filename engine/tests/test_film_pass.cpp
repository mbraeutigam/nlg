// Preview parity (docs/12 §6): film shader against the lab preview chain, ΔE2000 mean ≤ 0.5.
#include <algorithm>
#include <array>
#include <cmath>
#include <cstring>
#include <fstream>
#include <limits>
#include <map>
#include <set>

#include "develop/output.h"  // encode_srgb
#include "film/film_pass.h"
#include "film/film_settings_fields.h"  // NLG_FILM_SETTINGS_FIELDS
#include "film/module.h"  // set_module_param
#include "film/module_bake.h"
#include "film/film_extras.h"
#include "film/pack.h"  // parse_adjust
#include "film/passes.h"  // ScopedPassSplit (counts render passes)
#include "film/prepass.h"
#include "util/json.h"
#include "viewfinder/viewfinder.h"
#include "color_util.h"
#include "nlg_test.h"
#include "test_sets.h"
#include "vk/context.h"
#include "vk/resources.h"

using nlg::test::delta_e2000;
using nlg::test::read_floats;
using nlg::test::to_lab;

TEST(delta_e2000_reference_pair) {
    // Test pair from Sharma et al. (2005), table 1, no. 1: ΔE00 = 2.0425
    const double a[3] = {50.0, 2.6772, -79.7751}, b[3] = {50.0, 0.0, -82.7485};
    CHECK(std::fabs(delta_e2000(a, b) - 2.0425) < 1e-3);
}

// Film with halation (baked values of the module halation, Plan 5b): selected and strength a > 0
static bool has_halation(const nlg::preview::PreviewTables& t) {
    const auto& b = t.modules[nlg::preview::kModule_halation];
    return b.selected && b.values[nlg::preview::kBaked_halation_amount] > 0.0f;
}

static void check_parity(const std::string& dir_name);

// Statistics of the factor f = Σ output / Σ output(base) per pixel (paper texture) over all pixels with
// Σ output(base) > 0.003, like factor_stats in modules/paper_texture/lab.py: mean, spread and autocorrelation of
// f − mean per offset (dx, dy) over all pairs of valid pixels, divided by the variance.
struct FactorStats {
    double mean = 0.0, sd = 0.0;
    std::vector<double> ac;
};

static FactorStats factor_stats(const std::vector<float>& v, const std::vector<float>& v0, int w, int h,
                                const std::vector<std::pair<int, int>>& lags) {
    const size_t n = size_t(w) * h;
    std::vector<double> f(n, 0.0);
    std::vector<char> ok(n, 0);
    double s = 0.0, s2 = 0.0, cnt = 0.0;
    for (size_t p = 0; p < n; ++p) {
        const double b = double(v0[p * 3]) + v0[p * 3 + 1] + v0[p * 3 + 2];
        if (!(b > 3e-3)) continue;
        ok[p] = 1;
        f[p] = (double(v[p * 3]) + v[p * 3 + 1] + v[p * 3 + 2]) / b;
        s += f[p], s2 += f[p] * f[p], cnt += 1.0;
    }
    FactorStats st;
    st.mean = s / std::max(cnt, 1.0);
    st.sd = std::sqrt(std::max(0.0, s2 / std::max(cnt, 1.0) - st.mean * st.mean));
    for (const auto& [dx, dy] : lags) {
        double acc = 0.0, pairs = 0.0;
        for (int y = std::max(0, -dy); y < h - std::max(0, dy); ++y)
            for (int x = std::max(0, -dx); x < w - std::max(0, dx); ++x) {
                const size_t p = size_t(y) * w + x, q = size_t(y + dy) * w + (x + dx);
                if (!ok[p] || !ok[q]) continue;
                acc += (f[p] - st.mean) * (f[q] - st.mean);
                pairs += 1.0;
            }
        st.ac.push_back(acc / std::max(pairs, 1.0) / std::max(st.sd * st.sd, 1e-30));
    }
    return st;
}

// Statistics of the grain d = output − output(base) per pixel and channel over all pixels, like noise_stats in
// modules/grain/lab.py: mean and spread per channel, correlation of the channels (R–G, G–B, R–B) and autocorrelation of
// d − mean per offset (dx, dy) and channel over all pairs, divided by the variance.
struct NoiseStats {
    double mean[3] = {}, sd[3] = {}, cc[3] = {};
    std::vector<std::array<double, 3>> ac;
};

static NoiseStats noise_stats(const std::vector<float>& v, const std::vector<float>& v0, int w, int h,
                              const std::vector<std::pair<int, int>>& lags) {
    const size_t n = size_t(w) * h;
    std::vector<double> d(n * 3);
    NoiseStats st;
    for (size_t i = 0; i < n * 3; ++i) {
        d[i] = double(v[i]) - double(v0[i]);
        st.mean[i % 3] += d[i];
    }
    for (double& m : st.mean) m /= double(std::max<size_t>(n, 1));
    for (size_t i = 0; i < n * 3; ++i) d[i] -= st.mean[i % 3];
    double var[3] = {}, cov[3] = {};
    for (size_t p = 0; p < n; ++p) {
        const double* z = &d[p * 3];
        for (int k = 0; k < 3; ++k) var[k] += z[k] * z[k];
        cov[0] += z[0] * z[1], cov[1] += z[1] * z[2], cov[2] += z[0] * z[2];
    }
    for (int k = 0; k < 3; ++k) {
        var[k] = std::max(var[k] / double(std::max<size_t>(n, 1)), 1e-30);
        st.sd[k] = std::sqrt(var[k]);
    }
    const int pa[3] = {0, 1, 0}, pb[3] = {1, 2, 2};
    for (int i = 0; i < 3; ++i) st.cc[i] = cov[i] / double(std::max<size_t>(n, 1)) / std::sqrt(var[pa[i]] * var[pb[i]]);
    for (const auto& [dx, dy] : lags) {
        std::array<double, 3> acc{};
        double pairs = 0.0;
        for (int y = std::max(0, -dy); y < h - std::max(0, dy); ++y)
            for (int x = std::max(0, -dx); x < w - std::max(0, dx); ++x) {
                const double* a = &d[(size_t(y) * w + x) * 3];
                const double* b = &d[(size_t(y + dy) * w + (x + dx)) * 3];
                for (int k = 0; k < 3; ++k) acc[k] += a[k] * b[k];
                pairs += 1.0;
            }
        for (int k = 0; k < 3; ++k) acc[k] = acc[k] / std::max(pairs, 1.0) / var[k];
        st.ac.push_back(acc);
    }
    return st;
}

// Parity case with randomness ("compare": "stats" in parity.json, the sine hash hash12 rounds differently on the GPU than numpy):
// statistics against the case base instead of ΔE per pixel (limits: PARITY_STATS in lab/nlglab/cli.py).
// factor (paper texture): mean per side at most 0.1 standard deviations from 1 (plausibility: the relief raises and lowers
// equally much), spread relatively at most tolerance away from the engine, autocorrelation per offset from lags
// absolutely at most ac_tolerance (size and direction of the structure). coverage (dust): share of pixels with
// max |output − output(base)| > 0.01 within ±tolerance (relative); in engine and lab at least 50 of these
// pixels in all channels have the color color (bright 0.95 or dark 0.02, ±0.002 because of the fp16 output).
// noise (grain): per channel spread relatively at most tolerance away from the engine and mean at most 0.1
// standard deviations apart; correlation of the channels and autocorrelation per offset from lags absolutely at most
// ac_tolerance.
static void check_parity_stats(const std::string& name, const nlg::json::Value& c, int w, int h,
                               const std::vector<float>& out, const std::vector<float>& base,
                               const std::vector<float>& expected, const std::vector<float>& expected_base) {
    const size_t size = size_t(w) * h * 3;
    const bool sizes_ok =
        out.size() == size && base.size() == size && expected.size() == size && expected_base.size() == size;
    CHECK_MSG(sizes_ok, name);
    if (!sizes_ok) return;
    const std::string stat = c["stat"].str();
    const double tol = c["tolerance"].num();
    if (stat == "factor") {
        std::vector<std::pair<int, int>> lags;
        for (const auto& l : c["lags"].array) lags.emplace_back(int(l[0].num()), int(l[1].num()));
        const FactorStats e = factor_stats(out, base, w, h, lags);
        const FactorStats l = factor_stats(expected, expected_base, w, h, lags);
        std::printf("    %-20s Factor mean %.5f (Lab %.5f)  spread %.5f (Lab %.5f)\n", name.c_str(), e.mean,
                    l.mean, e.sd, l.sd);
        std::printf("    %-20s Autocorrelation", "");
        for (size_t i = 0; i < lags.size(); ++i)
            std::printf("  (%d,%d) %+.3f (Lab %+.3f)", lags[i].first, lags[i].second, e.ac[i], l.ac[i]);
        std::printf("\n");
        CHECK_MSG(e.sd > 1e-3, name + ": no effect");
        CHECK_MSG(std::fabs(e.mean - 1.0) <= 0.1 * e.sd && std::fabs(l.mean - 1.0) <= 0.1 * l.sd, name + ": mean");
        CHECK_MSG(std::fabs(l.sd - e.sd) <= tol * e.sd, name + ": spread");
        CHECK_MSG(!lags.empty(), name + ": lags are missing");
        const double ac_tol = c["ac_tolerance"].num();
        for (size_t i = 0; i < lags.size(); ++i)
            CHECK_MSG(std::fabs(l.ac[i] - e.ac[i]) <= ac_tol, name + ": Autocorrelation");
    } else if (stat == "noise") {
        std::vector<std::pair<int, int>> lags;
        for (const auto& l : c["lags"].array) lags.emplace_back(int(l[0].num()), int(l[1].num()));
        CHECK_MSG(!lags.empty(), name + ": lags are missing");
        const NoiseStats e = noise_stats(out, base, w, h, lags);
        const NoiseStats l = noise_stats(expected, expected_base, w, h, lags);
        const double ac_tol = c["ac_tolerance"].num();
        std::printf("    %-20s spread", name.c_str());
        for (int k = 0; k < 3; ++k) std::printf("  %.5f (Lab %.5f)", e.sd[k], l.sd[k]);
        std::printf("\n    %-20s channel correlation", "");
        for (int k = 0; k < 3; ++k) std::printf("  %+.3f (Lab %+.3f)", e.cc[k], l.cc[k]);
        std::printf("\n    %-20s Autocorrelation", "");
        for (size_t i = 0; i < lags.size(); ++i)
            std::printf("  (%d,%d) %+.3f/%+.3f/%+.3f (Lab %+.3f/%+.3f/%+.3f)", lags[i].first, lags[i].second, e.ac[i][0],
                        e.ac[i][1], e.ac[i][2], l.ac[i][0], l.ac[i][1], l.ac[i][2]);
        std::printf("\n");
        for (int k = 0; k < 3; ++k) {
            CHECK_MSG(e.sd[k] > 1e-4, name + ": no effect");
            CHECK_MSG(std::fabs(l.sd[k] - e.sd[k]) <= tol * e.sd[k], name + ": spread");
            CHECK_MSG(std::fabs(l.mean[k] - e.mean[k]) <= 0.1 * e.sd[k], name + ": mean");
            CHECK_MSG(std::fabs(l.cc[k] - e.cc[k]) <= ac_tol, name + ": channel correlation");
        }
        for (size_t i = 0; i < lags.size(); ++i)
            for (int k = 0; k < 3; ++k)
                CHECK_MSG(std::fabs(l.ac[i][k] - e.ac[i][k]) <= ac_tol, name + ": Autocorrelation");
    } else if (stat == "coverage") {
        const float color = static_cast<float>(c["color"].num());
        auto count = [color](const std::vector<float>& v, const std::vector<float>& v0, size_t& at_color) {
            size_t n = 0;
            at_color = 0;
            for (size_t p = 0; p < v.size() / 3; ++p) {
                float d = 0.0f, dc = 0.0f;
                for (int k = 0; k < 3; ++k) {
                    d = std::max(d, std::fabs(v[p * 3 + k] - v0[p * 3 + k]));
                    dc = std::max(dc, std::fabs(v[p * 3 + k] - color));
                }
                n += d > 0.01f;
                at_color += d > 0.01f && dc < 2e-3f;  // only covered pixels (not already in the color before)
            }
            return double(n) / double(v.size() / 3);
        };
        size_t ce = 0, cl = 0;
        const double ae = count(out, base, ce), al = count(expected, expected_base, cl);
        std::printf("    %-20s covered %.4f (lab %.4f)  pixels in dust color %.2f: %zu (Lab %zu)\n", name.c_str(), ae,
                    al, color, ce, cl);
        CHECK_MSG(al > 1e-3 && std::fabs(ae - al) <= tol * al, name);
        CHECK_MSG(ce >= 50 && cl >= 50, name + ": color of the dust");
    } else {
        CHECK_MSG(false, name + ": unknown statistic " + stat);
    }
}

TEST(film_shader_matches_lab_preview) {
    for (const char* name : kSets) {
        std::printf("    %s\n", name);
        check_parity(name);
    }
}

// Bounds for local errors in check_parity (docs/49 TST-04): 1.5 × the largest value measured on the emulator per group
// (preview sets, module sets under pack_ref, cases with the lamp input), measured 2026-12-10 at 61ffa20:
// core p99.9 1.52 / max 2.54 (lateral_ca_singlet), module 0.66 / 1.07, lamp 0.17 / 3.72 (lens_ghosts),
// mean in the window at the lamp 0.073.
struct LocalLimit {
    double p999, max;
};
constexpr LocalLimit kLimitCore{2.3, 3.8}, kLimitModule{1.0, 1.6}, kLimitLamp{0.25, 5.6};
constexpr double kLimitLampWindow = 0.11;

// Non-finite values and negative light (docs/49 TST-10): ΔE cannot see them, because to_lab clamps below 0 and NaN
// makes the sort undefined. The output must be finite and not go far below the minimum of the lab result.
static void check_range(const std::string& name, const std::vector<float>& out, const std::vector<float>& expected) {
    size_t bad = 0;
    float lo_out = 0.0f, lo_expected = 0.0f;
    for (float v : out) {
        if (!std::isfinite(v)) ++bad;
        else lo_out = std::min(lo_out, v);
    }
    for (float v : expected)
        if (std::isfinite(v)) lo_expected = std::min(lo_expected, v);
    CHECK_MSG(bad == 0, name + ": " + std::to_string(bad) + " non-finite values");
    // small undershoot near edges is normal (anamorphic: -0.0123 against the lab -0.0093 on 2026-12-10)
    CHECK_MSG(lo_out >= 1.5f * lo_expected - 1e-3f,
              name + ": minimum " + std::to_string(lo_out) + " below the lab minimum " + std::to_string(lo_expected));
}

static void check_parity(const std::string& dir_name) {
    const std::string dir = kRoot + dir_name;
    const char* kDir = dir.c_str();
    if (!std::ifstream(std::string(kDir) + "/parity/parity.json")) {
        ::nlg::test::skip(std::string("parity data is missing (") + kDir + ")");
        return;
    }
    nlg::json::Value info;
    std::string err;
    CHECK_MSG(nlg::test::read_json(std::string(kDir) + "/parity/parity.json", info, err), err);
    const int h = static_cast<int>(info["shape"][0].num()), w = static_cast<int>(info["shape"][1].num());
    std::vector<float> input;
    CHECK(read_floats(std::string(kDir) + "/parity/input.bin", input));
    CHECK(input.size() == size_t(w) * h * 3);

    nlg::vk::Context ctx;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    {
        nlg::preview::PreviewTables tables;
        CHECK_MSG(nlg::preview::load_from_directory(kDir, tables, err), err);
        nlg::preview::FilmPass pass(ctx);
        CHECK_MSG(pass.create(tables, err), err);
        // Results of the statistics cases ("compare": "stats") and their base cases; only these stay in memory
        std::set<std::string> keep;
        for (const auto& [name, c] : info["cases"].object) {
            if (const auto* cmp = c.find("compare"); cmp && cmp->str() == "stats") {
                keep.insert(name);
                keep.insert(c["base"].str());
            }
        }
        std::map<std::string, std::vector<float>> outs, expecteds;
        for (const auto& [name, c] : info["cases"].object) {
            // Values of the case are completely in uniforms, also the switch-offs of other modules (parity.off in
            // module.yaml, e.g. grain.strength = 0); otherwise the default from pass.defaults() applies
            nlg::preview::FilmSettings s = pass.defaults();
            // Pixel size on the film like DarkroomSession (develop.cpp) and the lab (PreviewRenderer, 35 mm):
            // 36 mm on the long side. Only the grain reads s.um_per_px (otherwise the baked value of the film).
            s.um_per_px = 36000.0f / float(std::max(w, h));
            // Controls under their name ("<module>.<control>", also core.*, e.g. core.ev, vignette.ev) via
            // set_module_param; missing ones keep the default. A key without a dot is an error.
            for (const auto& [key, v] : c["uniforms"].object) {
                CHECK_MSG(key.find('.') != std::string::npos, name + ": unknown key in uniforms: " + key);
                if (key.find('.') != std::string::npos)
                    CHECK_MSG(nlg::preview::set_module_param(s, key, static_cast<float>(v.num())), key);
            }
            // Frame entries (e.g. image region in the case vignette); without them the value from pass.defaults() stays.
            // orientation (EXIF code of the photo) goes to every module input of that name (haze.orientation); the
            // pass serves all cases, so each case starts at 1 (upright).
            int inputs_count = 0;
            const nlg::preview::ModuleInputInfo* inputs = nlg::preview::module_input_table(&inputs_count);
            auto set_orientation = [&](float o) {
                for (int i = 0; i < inputs_count; ++i)
                    if (std::string(inputs[i].name) == "orientation")
                        CHECK(pass.set_module_inputs(inputs[i].module_id, "orientation", &o, 1));
            };
            set_orientation(1.0f);
            // dim_ev (light that a plate is missing) goes to every module input of that name
            auto set_dim = [&](float ev) {
                for (int i = 0; i < inputs_count; ++i)
                    if (std::string(inputs[i].name) == "dim_ev")
                        CHECK(pass.set_module_inputs(inputs[i].module_id, "dim_ev", &ev, 1));
            };
            set_dim(0.0f);
            // depth: synthetic depth map of the scene like nlglab.scene_depth.parity_depth (24 × 32, rows rising from 0 at
            // the top edge to the value at the bottom edge); without it each case runs without a depth map
            CHECK_MSG(pass.set_scene_depth(nullptr, 0, 0, err), err);
            if (const auto* fr = c.find("frame")) {
                for (const auto& [key, v] : fr->object) {
                    if (key == "frame_w") s.frame_w = static_cast<float>(v.num());
                    else if (key == "frame_h") s.frame_h = static_cast<float>(v.num());
                    else if (key == "orientation") set_orientation(static_cast<float>(v.num()));
                    else if (key == "dim_ev") set_dim(static_cast<float>(v.num()));
                    else if (key == "um_per_px") s.um_per_px = static_cast<float>(v.num());
                    else if (key == "depth") {
                        constexpr int kRows = 24, kCols = 32;
                        std::vector<float> d(size_t(kRows) * kCols);
                        for (int j = 0; j < kRows; ++j)
                            for (int i = 0; i < kCols; ++i)
                                d[size_t(j) * kCols + i] = float((j + 0.5) / kRows * v.num());
                        CHECK_MSG(pass.set_scene_depth(d.data(), kCols, kRows, err), err);
                    }
                    else CHECK_MSG(false, name + ": unknown key in frame: " + key);
                }
            }
            pass.update(s);
            std::vector<float> out, expected, own_input;
            const std::vector<float>* in = &input;
            if (const auto* inp = c.find("input")) {  // own input, e.g. lamp for the halation
                CHECK(read_floats(std::string(kDir) + "/parity/" + inp->str(), own_input));
                in = &own_input;
            }
            {  // multiple exposure: further exposures from parity.json ("exposures"); a burst case has its own
                nlg::preview::OffscreenRenderer r(ctx, pass);
                CHECK_MSG(r.set_input(*in, w, h, err), err);
                const auto* ex = c.find("exposures");
                if (!ex) ex = info.find("exposures");
                if (ex) {
                    for (const auto& e : ex->array) {
                        std::vector<float> extra;
                        CHECK(read_floats(std::string(kDir) + "/parity/" + e.str(), extra));
                        CHECK_MSG(r.add_exposure(extra, w, h, err, int(ex->array.size()) + 1), err);
                    }
                }
                CHECK_MSG(r.render(out, err), err);
            }
            CHECK(read_floats(std::string(kDir) + "/parity/" + c["file"].str(), expected));
            if (dir_name.rfind("pack_ref/", 0) != 0) {  // store result for inspection (adb pull), not for the many pack cases
                std::ofstream dump(std::string(kDir) + "/parity/shader_" + name + ".bin", std::ios::binary);
                dump.write(reinterpret_cast<const char*>(out.data()), static_cast<std::streamsize>(out.size() * sizeof(float)));
            }
            if (keep.count(name)) {
                outs[name] = out;
                expecteds[name] = expected;
            }
            if (const auto* cmp = c.find("compare"); cmp && cmp->str() == "stats") continue;
            const bool sizes_ok = out.size() == size_t(w) * h * 3 && expected.size() == out.size();
            CHECK_MSG(sizes_ok, name + ": size (render " + std::to_string(out.size()) + ", reference " +
                                    std::to_string(expected.size()) + ")");
            if (!sizes_ok) continue;
            // to_lab clamps below 0 and NaN breaks the sort: count non-finite values, compare the minimum with the lab
            check_range(name, out, expected);
            std::vector<double> de(size_t(w) * h);
            for (size_t i = 0; i < de.size(); ++i) {
                double la[3], lb[3];
                to_lab(&expected[i * 3], la);
                to_lab(&out[i * 3], lb);
                de[i] = delta_e2000(la, lb);
            }
            double mean = 0;
            for (double d : de) mean += d;
            mean /= de.size();
            std::vector<double> sorted = de;
            std::sort(sorted.begin(), sorted.end());
            const double p95 = sorted[sorted.size() * 95 / 100];
            const double p999 = sorted[sorted.size() * 999 / 1000];
            std::printf("    %-20s ΔE2000 mean %.3f  p95 %.3f  p99.9 %.3f  max %.3f\n", name.c_str(), mean, p95, p999,
                        sorted.back());
            CHECK_MSG(mean <= 0.5 && p95 <= 1.0, name);
            // Local errors (halo, seam, edge of a prepass) move neither mean nor p95: p99.9 and max per group
            const bool lamp = c.find("input") && c["input"].str() == "input_lamp.bin";
            const LocalLimit& lim = lamp ? kLimitLamp : dir_name.rfind("pack_ref/", 0) == 0 ? kLimitModule : kLimitCore;
            CHECK_MSG(p999 <= lim.p999 && sorted.back() <= lim.max, name + ": local error (p99.9 or max)");
            if (lamp) {  // mean in a 64 × 64 window around the lamp (8 × 8 px in the center of the input)
                double sum = 0.0;
                int n = 0;
                for (int y = std::max(0, h / 2 - 32); y < std::min(h, h / 2 + 32); ++y)
                    for (int x = std::max(0, w / 2 - 32); x < std::min(w, w / 2 + 32); ++x, ++n)
                        sum += de[size_t(y) * w + x];
                std::printf("    %-20s ΔE2000 mean at the lamp %.3f\n", name.c_str(), sum / n);
                CHECK_MSG(sum / n <= kLimitLampWindow, name + ": error at the lamp");
            }
            // Neutral output: every gray point stays gray (R = G = B). Deep shadows (below 0.05) excluded: under
            // tungsten light the reciprocity hits the weakly exposed z̄ layer harder there (docs/45 §4).
            // The chain computes tables and intermediate values in half precision (16 bit): about 0.3 % error per layer.
            // The neutral output converts the layer exposure to sRGB with large counterweights (toRgb about 3.0 / −2.1 /
            // −0.5) and thereby amplifies it about fivefold, toneContrast 1.4 once more. Measured 2026-11-19:
            // lab reference 2.8 % (without 16-bit rounding 0.9 %), shader 2.2 %; less than one step of 255 in the JPEG.
            // Limit 2.5 %.
            if (name == "gray_ramp") {
                double worst = 0.0;
                for (size_t i = 0; i < de.size(); ++i) {
                    const float* c = &out[i * 3];
                    const float mx = std::max({c[0], c[1], c[2]}), mn = std::min({c[0], c[1], c[2]});
                    if (mx > 0.05f) worst = std::max(worst, double(mx - mn) / mx);
                }
                std::printf("    gray_ramp: largest deviation from gray %.4f\n", worst);
                CHECK_MSG(worst < 0.025, "gray_ramp not gray");
            }
        }
        for (const auto& [name, c] : info["cases"].object) {
            const auto* cmp = c.find("compare");
            if (!cmp || cmp->str() != "stats") continue;
            const std::string base = c["base"].str();
            CHECK_MSG(outs.count(base) && expecteds.count(base), name + ": case base is missing (" + base + ")");
            if (!outs.count(base) || !expecteds.count(base)) continue;
            check_parity_stats(name, c, w, h, outs[name], outs[base], expecteds[name], expecteds[base]);
        }
    }
    nlg::vk::destroy_context(ctx);
}

// Creative blocks in the viewfinder (docs/13 §7): baked from the pack (lab reference pack_ref), same parity threshold
TEST(film_shader_creative_modules_match_lab) {
    for (const char* name : kCreativeSets) {
        std::printf("    %s\n", name);
        check_parity(std::string("pack_ref/") + name);
    }
}

// Zoom in the darkroom: a region equals the same region of the whole drawing (grain, halation,
// adjacency effects, Mackie lines, light leak, graduated filter, dodge and burn, light sources); also at the image edge
TEST(film_shader_region_equals_whole) {
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    for (const char* name : {"warm400_sabattier_mackie", "bwneutral400_sabattier_papier_mackie", "cinemanight400_rueckwand",
                             "warm400_verlauf", "cinemanight400_rand", "warm400_aura"}) {
        const std::string dir = std::string(kRoot) + "pack_ref/" + name;
        std::vector<float> input;
        if (!read_floats(dir + "/parity/input.bin", input)) {
            ::nlg::test::skip(std::string(name) + " is missing");
            continue;
        }
        const int w = 454, h = 306;
        CHECK(input.size() == size_t(w) * h * 3);
        nlg::preview::PreviewTables tables;
        CHECK_MSG(nlg::preview::load_from_directory(dir, tables, err), err);
        nlg::preview::FilmPass pass(ctx);
        CHECK_MSG(pass.create(tables, err), err);
        nlg::preview::FilmSettings s = pass.defaults();
        s.frame = 7;  // grain on, fixed pattern
        pass.update(s);
        std::vector<uint8_t> whole;
        {
            nlg::preview::OffscreenRenderer r(ctx, pass);
            CHECK_MSG(r.set_input(input, w, h, err) && r.render_rgba8(whole, nullptr, err), err);
        }
        const int rw = 120, rh = 90;
        int worst = 0;
        nlg::preview::OffscreenRenderer r(ctx, pass);
        r.set_region(rw, rh);
        CHECK_MSG(r.set_input(input, w, h, err), err);
        for (const auto& p : std::vector<std::pair<int, int>>{{170, 110}, {0, 0}, {w, h}, {300, 7}}) {
            std::vector<uint8_t> part;
            int ox = -1, oy = -1;
            CHECK_MSG(r.render_region_rgba8(p.first, p.second, part, ox, oy, err), err);
            CHECK(ox == std::clamp(p.first, 0, w - rw) && oy == std::clamp(p.second, 0, h - rh));
            CHECK(part.size() == size_t(rw) * rh * 4);
            for (int y = 0; y < rh; ++y)
                for (int x = 0; x < rw; ++x)
                    for (int c = 0; c < 3; ++c)
                        worst = std::max(worst, std::abs(int(part[(size_t(y) * rw + x) * 4 + c]) -
                                                         int(whole[(size_t(y + oy) * w + x + ox) * 4 + c])));
        }
        std::printf("    %-36s max. deviation %d/255\n", name, worst);
        CHECK_MSG(worst <= 1, std::string(name) + ": region differs");
    }
    nlg::vk::destroy_context(ctx);
}

// Strips (12 M3, 50 MP): film chain drawn in strips equals the whole drawing, also with grain,
// halation, adjacency effects, Mackie lines, light leak, graduated filter, dodge and burn and light sources
TEST(film_shader_tiles_equal_whole) {
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    for (const char* name : {"warm400_sabattier_mackie", "bwneutral400_sabattier_papier_mackie", "cinemanight400_rueckwand",
                             "warm400_verlauf", "cinemanight400_rand", "warm400_aura"}) {
        const std::string dir = std::string(kRoot) + "pack_ref/" + name;
        std::vector<float> input;
        if (!read_floats(dir + "/parity/input.bin", input)) {
            ::nlg::test::skip(std::string(name) + " is missing");
            continue;
        }
        const int w = 454, h = 306;  // color chart of the parity vectors
        CHECK(input.size() == size_t(w) * h * 3);
        nlg::preview::PreviewTables tables;
        CHECK_MSG(nlg::preview::load_from_directory(dir, tables, err), err);
        nlg::preview::FilmPass pass(ctx);
        CHECK_MSG(pass.create(tables, err), err);
        nlg::preview::FilmSettings s = pass.defaults();
        s.frame = 7;  // grain on, fixed pattern
        pass.update(s);
        std::vector<float> whole, tiled;
        {
            nlg::preview::OffscreenRenderer r(ctx, pass);
            CHECK_MSG(r.set_input(input, w, h, err) && r.render(whole, err), err);
        }
        int tiles = 0;
        {
            nlg::preview::OffscreenRenderer r(ctx, pass);
            r.set_tile_rows(40);
            CHECK_MSG(r.set_input(input, w, h, err) && r.render(tiled, err), err);
            tiles = r.tile_count();
        }
        double worst = 0.0;
        for (size_t i = 0; i < whole.size() && i < tiled.size(); ++i)
            worst = std::max(worst, double(std::fabs(whole[i] - tiled[i])) / std::max(0.05, double(std::fabs(whole[i]))));
        std::printf("    %-36s %d strips, max. deviation %.2e\n", name, tiles, worst);
        CHECK_MSG(tiles >= 6, std::string(name) + ": no strips");
        CHECK_MSG(whole.size() == tiled.size() && worst <= 2e-3, std::string(name) + ": strips differ");
    }
    nlg::vk::destroy_context(ctx);
}

// One set layout for all films (docs/38): films share layout and sampler, so that pipelines are film-independent; the
// layout lives as long as a holder has it and is created anew afterwards.
TEST(film_set_layout_is_shared) {
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    nlg::preview::PreviewTables ta, tb;
    if (!nlg::preview::load_from_directory(std::string(kRoot) + kSets[0], ta, err) ||
        !nlg::preview::load_from_directory(std::string(kRoot) + kSets[2], tb, err)) {
        ::nlg::test::skip(std::string("tables are missing (") + err + ")");
        nlg::vk::destroy_context(ctx);
        return;
    }
    std::shared_ptr<const nlg::preview::FilmSetLayout> held;
    {
        nlg::preview::FilmPass a(ctx), b(ctx);
        CHECK_MSG(a.create(ta, err), err);
        CHECK_MSG(b.create(tb, err), err);
        CHECK(a.set_layout() != VK_NULL_HANDLE);
        CHECK(a.set_layout() == b.set_layout());
        CHECK(a.shared_layout() == b.shared_layout());
        CHECK(a.set() != b.set());
        held = a.shared_layout();
        CHECK_MSG(a.create(tb, err), err);  // create anew: same layout, no second one
        CHECK(a.set_layout() == held->layout());
    }
    {
        nlg::preview::FilmPass c(ctx);  // films gone, the holder keeps the layout
        CHECK_MSG(c.create(ta, err), err);
        CHECK(c.shared_layout() == held);
    }
    CHECK(held.use_count() == 1);
    held.reset();
    {
        nlg::preview::FilmPass d(ctx);  // all holders gone: new layout
        CHECK_MSG(d.create(ta, err), err);
        CHECK(d.set_layout() != VK_NULL_HANDLE);
    }
    nlg::vk::destroy_context(ctx);
}

// Viewfinder values without GPU (viewfinder_settings, module.yaml viewfinder_set and without_hq): always no grain; without
// HQ preview additionally no bloom, color fringing, lateral CA, no halation and adjacency effects. Other controls stay.
TEST(viewfinder_settings_module_values) {
    nlg::preview::FilmSettings s;
    s.grain = s.bloom = s.fringe = s.lateral_ca = s.halation = s.adjacency = 0.7f;
    s.ev = 1.5f;
    const nlg::preview::FilmSettings hq = nlg::preview::viewfinder_settings(s, true);
    CHECK(hq.grain == 0.0f);
    CHECK(hq.bloom == 0.7f && hq.fringe == 0.7f && hq.lateral_ca == 0.7f && hq.halation == 0.7f &&
          hq.adjacency == 0.7f && hq.ev == 1.5f);
    const nlg::preview::FilmSettings lo = nlg::preview::viewfinder_settings(s, false);
    CHECK(lo.grain == 0.0f && lo.bloom == 0.0f && lo.fringe == 0.0f && lo.lateral_ca == 0.0f && lo.halation == 0.0f &&
          lo.adjacency == 0.0f);
    CHECK(lo.ev == 1.5f);
    // without_hq alone leaves the grain (the photo calls neither of the two)
    CHECK(nlg::preview::without_hq(s).grain == 0.7f);
}

// HQ preview in the viewfinder off (docs/09 §4.1): no prepass (light sources, bloom, halation, adjacency effects) and no
// lateral CA; with HQ on the viewfinder computes them as before.
TEST(viewfinder_without_hq_skips_extras_and_ca) {
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    const std::string dir = std::string(kRoot) + "pack_ref/warm400_aura";  // light source block, halation, adjacency effects
    std::vector<float> input;
    nlg::preview::PreviewTables tables;
    if (!read_floats(dir + "/parity/input.bin", input) || !nlg::preview::load_from_directory(dir, tables, err)) {
        ::nlg::test::skip("warm400_aura is missing");
        nlg::vk::destroy_context(ctx);
        return;
    }
    const int w = 454, h = 306;
    const float um = 5.0f;  // adjacency effects only from σ ≥ 0.5 pixel
    {
        nlg::preview::FilmPass pass(ctx);
        CHECK_MSG(pass.create(tables, err), err);
        nlg::preview::FilmSettings s = pass.defaults();
        s.lateral_ca = 10.0f;
        s.bloom = 1.0f;
        nlg::preview::FilmExtras extras(ctx, pass);
        extras.set_viewfinder(true);
        pass.update(s);
        CHECK_MSG(extras.prepare(w, h, um, err), err);
        const int on = extras.active_stages();
        std::printf("    Prepasses with HQ %d\n", on);
        CHECK_MSG(on >= 3, "with HQ: light sources, halation and adjacency effects expected");
        extras.set_hq(false);
        pass.update(nlg::preview::without_hq(s));
        CHECK_MSG(extras.prepare(w, h, um, err), err);
        CHECK_MSG(extras.active_stages() == 0, "without HQ a prepass is still running");
        CHECK(pass.last_settings().lateral_ca == 0.0f && pass.last_settings().bloom == 0.0f);
        extras.set_hq(true);  // on again: everything as before
        pass.update(s);
        CHECK_MSG(extras.prepare(w, h, um, err), err);
        CHECK(extras.active_stages() == on);
    }
    {  // lateral CA: visible with HQ, without HQ equal to the image without lateral CA
        nlg::preview::FilmPass pass(ctx);
        CHECK_MSG(pass.create(tables, err), err);
        nlg::preview::FilmSettings plain = nlg::preview::without_hq(pass.defaults());
        nlg::preview::FilmSettings ca = plain;
        ca.lateral_ca = 10.0f;
        auto render = [&](const nlg::preview::FilmSettings& st, std::vector<float>& out) {
            pass.update(st);
            nlg::preview::OffscreenRenderer r(ctx, pass);
            CHECK_MSG(r.set_input(input, w, h, err) && r.render(out, err), err);
        };
        std::vector<float> a, b, c;
        render(ca, a);
        render(nlg::preview::without_hq(ca), b);
        render(plain, c);
        double diff_ca = 0.0;
        for (size_t i = 0; i < a.size() && i < b.size(); ++i) diff_ca = std::max(diff_ca, double(std::fabs(a[i] - b[i])));
        std::printf("    Lateral CA: Largest deviation with versus without HQ %.3g\n", diff_ca);
        CHECK_MSG(diff_ca > 1e-3, "lateral CA has no effect in the test");
        CHECK_MSG(b == c, "without HQ a lateral CA remains");
    }
    nlg::vk::destroy_context(ctx);
}

// Prepasses from the generated registry (Plan 1, task 6; Plan 2a, task 7): light sources (scene_optics) and halation
// are modules with a prepass. scene_optics runs before halation, because halation_src reads the light sources via lens_light
// (halation: reads: [scene_optics.light]). FilmExtras counts a prepass only if it draws something.
TEST(prepass_registry_has_scene_optics_and_halation) {
    int n = 0;
    const auto* table = nlg::preview::prepass_table(&n);
    int optics = -1, halation = -1;
    for (int i = 0; i < n; ++i) {
        if (std::string(table[i].first) == "scene_optics") optics = i;
        if (std::string(table[i].first) == "halation") halation = i;
    }
    CHECK_MSG(optics >= 0, "prepass_table does not contain scene_optics");
    CHECK_MSG(halation >= 0, "prepass_table does not contain halation");
    CHECK_MSG(optics < halation, "scene_optics must run before halation");
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    {
        nlg::preview::PreviewTables tables;
        CHECK_MSG(nlg::preview::load_from_directory(std::string(kRoot) + "warm400", tables, err), err);
        CHECK_MSG(has_halation(tables), "warm400 without halation");
        nlg::preview::FilmPass pass(ctx);
        CHECK_MSG(pass.create(tables, err), err);
        nlg::preview::FilmExtras extras(ctx, pass);
        nlg::preview::FilmSettings s = pass.defaults();
        s.halation = 0.0f;
        s.bloom = 0.0f;
        pass.update(s);
        CHECK_MSG(extras.prepare(454, 306, 5.0f, err), err);
        const int off = extras.active_stages();
        s.halation = 1.0f;
        pass.update(s);
        CHECK_MSG(extras.prepare(454, 306, 5.0f, err), err);
        const int on = extras.active_stages();
        std::printf("    Prepasses without halation %d, with %d\n", off, on);
        CHECK(on == off + 1);
        // Bloom switches the prepass scene_optics on and off again (warm400 has no light source blocks)
        CHECK_MSG(tables.scene_ops.empty(), "warm400 with light source blocks");
        s.bloom = 1.0f;
        pass.update(s);
        CHECK_MSG(extras.prepare(454, 306, 5.0f, err), err);
        const int bloom = extras.active_stages();
        s.bloom = 0.0f;
        pass.update(s);
        CHECK_MSG(extras.prepare(454, 306, 5.0f, err), err);
        std::printf("    Prepasses with bloom %d, then without %d\n", bloom, extras.active_stages());
        CHECK(bloom == on + 1 && extras.active_stages() == on);
    }
    nlg::vk::destroy_context(ctx);
}

// All prepasses from the generated registry (Plan 2b, tasks 3 and 7; general since Plan 5b, task 2): FilmExtras
// keeps no fixed list but creates one prepass per entry of prepass_table. Every module with a texture from
// a prepass is in the registry and vice versa. The order satisfies all edges from prepass_reads (every
// module that is read comes before); the known prepasses appear as a subsequence, a new module does not change the test.
// Per entry module_id() equals the name and scope() the scope from module.yaml (prepass_scope).
// active_stages counts exactly the prepasses that draw something after tables and controls.
TEST(prepass_registry_has_all) {
    int n = 0;
    const auto* table = nlg::preview::prepass_table(&n);
    std::string got;
    for (int i = 0; i < n; ++i) got += std::string(i ? ", " : "") + table[i].first;
    std::printf("    prepass_table: %s\n", got.c_str());
    auto index_of = [&](const std::string& id) {
        for (int i = 0; i < n; ++i)
            if (id == table[i].first) return i;
        return -1;
    };
    auto in_registry = [&](const std::string& id) { return index_of(id) >= 0; };
    for (int i = 0; i < n; ++i) {  // edges from reads: the module that is read runs before
        int nr = 0;
        const char* const* r = nlg::preview::prepass_reads(i, &nr);
        for (int k = 0; k < nr; ++k) {
            const int j = index_of(r[k]);
            CHECK_MSG(j >= 0 && j < i, std::string(table[i].first) + " reads " + r[k] + ", order: " + got);
        }
    }
    const std::vector<std::string> known = {"scene_optics", "halation", "sabattier_film", "adjacency", "sabattier_paper"};
    size_t found = 0;
    for (int i = 0; i < n && found < known.size(); ++i)
        if (known[found] == table[i].first) ++found;
    CHECK_MSG(found == known.size(), "Subsequence scene_optics, halation, sabattier_film, adjacency, sabattier_paper "
                                     "is missing: " + got);
    int tn = 0;
    const auto* tex = nlg::preview::module_texture_table(&tn);
    for (int i = 0; i < tn; ++i) {  // texture from a prepass ⇔ module in the registry
        const bool prepass = tex[i].source == nlg::preview::ModuleTextureSource::Prepass;
        CHECK_MSG(prepass == in_registry(tex[i].module), std::string(tex[i].module) + "." + tex[i].name);
    }
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    {
        nlg::preview::PreviewTables tables;
        CHECK_MSG(nlg::preview::load_from_directory(std::string(kRoot) + "warm400", tables, err), err);
        nlg::preview::FilmPass pass(ctx);
        CHECK_MSG(pass.create(tables, err), err);
        for (int i = 0; i < n; ++i) {  // factory creates the prepass of the entry
            const auto p = table[i].second(ctx, pass);
            CHECK_MSG(p && std::string(p->module_id()) == table[i].first, table[i].first);
            CHECK_MSG(p && p->scope() == nlg::preview::prepass_scope(i),
                      std::string(table[i].first) + ": scope() differs from module.yaml");
        }
    }
    // Count: Mackie lines depend only on the baked values (module sabattier_film or sabattier_paper selected, strength > 0),
    // halation, adjacency effects and bloom additionally on their controls
    for (const char* name : {"warm400_sabattier_mackie", "bwneutral400_sabattier_papier_mackie"}) {
        nlg::preview::PreviewTables tables;
        if (!nlg::preview::load_from_directory(std::string(kRoot) + "pack_ref/" + name, tables, err)) {
            CHECK_MSG(false, std::string(name) + ": " + err);
            continue;
        }
        const auto& sf = tables.modules[nlg::preview::kModule_sabattier_film];
        const auto& sp = tables.modules[nlg::preview::kModule_sabattier_paper];
        const bool mackie = (sf.selected && sf.values[nlg::preview::kBaked_sabattier_film_mackie] > 0.0f) ||
                            (sp.selected && sp.values[nlg::preview::kBaked_sabattier_paper_mackie] > 0.0f);
        CHECK_MSG(mackie, std::string(name) + " without Mackie lines");
        CHECK_MSG(tables.scene_ops.empty(), std::string(name) + " with light source blocks");
        const float um = 5.0f;  // adjacency effects and Mackie lines only from σ ≥ 0.5 pixel
        nlg::preview::FilmPass pass(ctx);
        CHECK_MSG(pass.create(tables, err), err);
        nlg::preview::FilmExtras extras(ctx, pass);
        nlg::preview::FilmSettings s = pass.defaults();
        s.halation = 0.0f;
        s.adjacency = 0.0f;
        s.bloom = 0.0f;
        pass.update(s);
        CHECK_MSG(extras.prepare(454, 306, um, err), err);
        const int off = extras.active_stages();
        s.halation = 1.0f;
        s.adjacency = 1.0f;
        s.bloom = 1.0f;
        pass.update(s);
        CHECK_MSG(extras.prepare(454, 306, um, err), err);
        const int on = extras.active_stages();
        const int halation = int(has_halation(tables));
        const int adjacency = int(tables.modules[nlg::preview::kModule_adjacency].selected);
        std::printf("    %s: Prepasses with controls 0: %d, with controls on: %d (halation %d, adjacency effects %d, bloom 1)\n",
                    name, off, on, halation, adjacency);
        CHECK_MSG(off == 1, std::string(name) + ": only the Mackie lines expected");
        CHECK_MSG(on == off + halation + adjacency + 1, name);
    }
    nlg::vk::destroy_context(ctx);
}

// Device limit (spec §5.5, Plan 5b, task 2): the film shader needs kFilmTextureCount textures in one stage
// (9 in the core plus module textures, generated). The device must allow them (maxPerStageDescriptorSampledImages);
// FilmPass::create checks that with check_texture_limit. Plus an artificially too small limit: false and both numbers.
TEST(film_texture_count_within_device_limit) {
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    VkPhysicalDeviceProperties props{};
    vkGetPhysicalDeviceProperties(ctx.physical, &props);
    const uint32_t limit = props.limits.maxPerStageDescriptorSampledImages;
    const uint32_t need = nlg::preview::kFilmTextureCount;
    std::printf("    Film shader: %u textures, device allows %u\n", need, limit);
    CHECK_MSG(need <= limit, "Device allows only " + std::to_string(limit));
    err.clear();
    CHECK(nlg::preview::check_texture_limit(need, limit, err) && err.empty());
    CHECK(!nlg::preview::check_texture_limit(need, need - 1, err));
    std::printf("    Error expected: %s\n", err.c_str());
    CHECK(err.find(std::to_string(need)) != std::string::npos && err.find(std::to_string(need - 1)) != std::string::npos);
    nlg::vk::destroy_context(ctx);
}

// Order global before tile (check_prepass_scopes, without GPU): a global prepass that reads the texture of a
// strip prepass is an error; tile reads global or global reads global is allowed. Plus the generated
// table prepass_reads: halation reads scene_optics, adjacency reads sabattier_film.
TEST(prepass_registry_global_before_tile) {
    using nlg::preview::PrepassScope;
    std::string err;
    const std::vector<nlg::preview::PrepassNode> ok = {
        {"scene_optics", PrepassScope::Global, {}},
        {"halation", PrepassScope::Global, {"scene_optics"}},
        {"adjacency", PrepassScope::Tile, {"scene_optics", "halation"}},
    };
    CHECK_MSG(nlg::preview::check_prepass_scopes(ok, err), err);
    const std::vector<nlg::preview::PrepassNode> bad = {
        {"sabattier_film", PrepassScope::Tile, {}},
        {"halation", PrepassScope::Global, {"sabattier_film"}},
    };
    err.clear();
    CHECK(!nlg::preview::check_prepass_scopes(bad, err));
    std::printf("    Error expected: %s\n", err.c_str());
    CHECK(err.find("halation") != std::string::npos && err.find("sabattier_film") != std::string::npos);

    int n = 0;
    const auto* table = nlg::preview::prepass_table(&n);
    auto reads_of = [&](const std::string& id) {
        std::vector<std::string> out;
        for (int i = 0; i < n; ++i) {
            if (id != table[i].first) continue;
            int nr = 0;
            const char* const* r = nlg::preview::prepass_reads(i, &nr);
            out.assign(r, r + nr);
        }
        return out;
    };
    auto has = [](const std::vector<std::string>& v, const char* s) {
        return std::find(v.begin(), v.end(), std::string(s)) != v.end();
    };
    CHECK(reads_of("scene_optics").empty());
    CHECK(has(reads_of("halation"), "scene_optics"));
    CHECK(has(reads_of("adjacency"), "sabattier_film"));
    int nr = -1;
    CHECK(nlg::preview::prepass_reads(n, &nr) == nullptr && nr == 0);
}

// Strip margin (prepass.h contract): upper bound from the tables. The adjacency effects report their margin even at
// control 0, because the OffscreenRenderer computes the margin once on creation and the control can change afterwards.
TEST(film_tile_margin_independent_of_strength) {
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    {
        nlg::preview::PreviewTables tables;
        CHECK_MSG(nlg::preview::load_from_directory(std::string(kRoot) + "warm400", tables, err), err);
        CHECK_MSG(tables.modules[nlg::preview::kModule_adjacency].selected &&
                      !tables.modules[nlg::preview::kModule_sabattier_film].selected &&
                      !tables.modules[nlg::preview::kModule_sabattier_paper].selected,
                  "warm400 without adjacency effects or with Sabattier");
        nlg::preview::FilmPass pass(ctx);
        CHECK_MSG(pass.create(tables, err), err);
        nlg::preview::FilmExtras extras(ctx, pass);
        const float um = 5.0f;
        nlg::preview::FilmSettings s = pass.defaults();
        s.adjacency = 0.0f;
        pass.update(s);
        CHECK_MSG(extras.prepare(454, 306, um, err), err);
        const int off = extras.tile_margin(um);
        s.adjacency = 1.0f;
        pass.update(s);
        CHECK_MSG(extras.prepare(454, 306, um, err), err);
        const int on = extras.tile_margin(um);
        float r = 0.0f;
        for (int i = 0; i < 3; ++i)
            r = std::max(r, 4.0f * tables.modules[nlg::preview::kModule_adjacency]
                                       .values[size_t(nlg::preview::kBaked_adjacency_radius_um + i)] / um);
        const int want = int(std::ceil(r)) + 2;  // ceil(max 4σ) plus reserve
        std::printf("    Margin with adjacency effects 0: %d, at 1: %d, expected %d\n", off, on, want);
        CHECK(off == on && on == want);
    }
    nlg::vk::destroy_context(ctx);
}

// Shared prepass TileBlurPrepass (Plan 5b, task 4): adjacency, sabattier_film and sabattier_paper each create via
// their factory one instance with its own configuration. module_id() reports the module name, scope() is Tile, and
// tile_margin_px equals the values of the old class Adjacency (kinds Adjacency, MackieFilm, MackiePaper), measured before
// the move on HEAD de7161ac. Without a selected module the margin is 0.
TEST(tile_blur_prepass_kinds_match_modules) {
    struct Case {
        const char* module;
        const char* set;    // tables with the module
        const char* plain;  // tables in which the module blurs nothing; nullptr: set without selection of the module
        int margin_um5, margin_um1_7, margin_plain;  // at 5 µm/px and 1.7 µm/px; plain at 5 µm/px
    };
    const Case cases[] = {
        {"sabattier_film", "pack_ref/warm400_sabattier_mackie", "pack_ref/warm400_sabattier", 56, 165, 0},
        {"adjacency", "pack_ref/warm400_sabattier_mackie", nullptr, 44, 130, 0},
        {"sabattier_paper", "pack_ref/bwneutral400_sabattier_papier_mackie", "pack_ref/bwneutral400_sabattier_papier",
         56, 165, 0},
    };
    int n = 0;
    const auto* table = nlg::preview::prepass_table(&n);
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    for (const Case& c : cases) {
        int idx = -1;
        for (int i = 0; i < n; ++i)
            if (std::string(table[i].first) == c.module) idx = i;
        CHECK_MSG(idx >= 0, std::string("prepass_table without ") + c.module);
        if (idx < 0) continue;
        int mn = 0, mod = -1;
        const auto* mods = nlg::preview::module_table(&mn);
        for (int i = 0; i < mn; ++i)
            if (std::string(mods[i].id) == c.module) mod = i;
        CHECK_MSG(mod >= 0, std::string("module_table without ") + c.module);
        if (mod < 0) continue;
        int margins[3] = {-1, -1, -1};
        const char* sets[2] = {c.set, c.plain ? c.plain : c.set};
        for (int k = 0; k < 2; ++k) {
            nlg::preview::PreviewTables tables;
            if (!nlg::preview::load_from_directory(std::string(kRoot) + sets[k], tables, err)) {
                CHECK_MSG(false, std::string(sets[k]) + ": " + err);
                continue;
            }
            if (k == 1 && !c.plain) tables.modules[size_t(mod)].selected = false;
            nlg::preview::FilmPass pass(ctx);
            CHECK_MSG(pass.create(tables, err), err);
            const auto p = table[idx].second(ctx, pass);
            CHECK_MSG(p && std::string(p->module_id()) == c.module, c.module);
            CHECK_MSG(p && p->scope() == nlg::preview::PrepassScope::Tile, std::string(c.module) + ": scope() is not Tile");
            if (!p) continue;
            const nlg::preview::FilmSettings s = pass.defaults();
            if (k == 0) {
                margins[0] = p->tile_margin_px(s, 5.0f);
                margins[1] = p->tile_margin_px(s, 1.7f);
            } else {
                margins[2] = p->tile_margin_px(s, 5.0f);
            }
        }
        std::printf("    %s: Margin at 5 µm/px %d, at 1.7 µm/px %d, %s %d (expected %d, %d, %d)\n", c.module, margins[0],
                    margins[1], c.plain ? c.plain : "without selection",
                    margins[2], c.margin_um5, c.margin_um1_7, c.margin_plain);
        CHECK_MSG(margins[0] == c.margin_um5 && margins[1] == c.margin_um1_7 && margins[2] == c.margin_plain, c.module);
    }
    nlg::vk::destroy_context(ctx);
}

// Module textures and inputs (Plan 2a, task 2, R11-3): unknown modules, modules without a bindable texture and
// unknown inputs report false instead of silently doing nothing.
TEST(film_module_unknown_is_reported) {
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    {
        nlg::preview::PreviewTables tables;
        CHECK_MSG(nlg::preview::load_from_directory(std::string(kRoot) + "warm400", tables, err), err);
        nlg::preview::FilmPass pass(ctx);
        CHECK_MSG(pass.create(tables, err), err);
        const float v[nlg::preview::kModuleInputCount] = {};
        CHECK(!pass.set_module_texture("nope", VK_NULL_HANDLE, {}));
        CHECK(!pass.set_module_texture("vignette", VK_NULL_HANDLE, {}));  // module without texture
        CHECK(!pass.set_module_texture("halation", "nope", VK_NULL_HANDLE, {}));  // unknown texture name
        CHECK(!pass.set_module_inputs("nope", "amount", v, 3));
        CHECK(!pass.set_module_inputs("halation", "amount", v, 3));  // module without inputs
        CHECK(pass.set_module_inputs("adjacency", "amount", v, 3));
        CHECK(pass.set_module_texture("halation", VK_NULL_HANDLE, {}));
        CHECK(pass.set_module_texture("halation", "halo", VK_NULL_HANDLE, {}));
    }
    nlg::vk::destroy_context(ctx);
}

// Named inputs (Plan 4a, task 9): set_module_inputs by module and input from module.yaml inputs. Unknown
// module, unknown input, wrong number of values and missing values report false and change nothing; otherwise the
// values land in their place kInput_<id>_<name>.
TEST(film_module_inputs_by_name) {
    using namespace nlg::preview;
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    {
        PreviewTables tables;
        CHECK_MSG(load_from_directory(std::string(kRoot) + "warm400", tables, err), err);
        FilmPass pass(ctx);
        CHECK_MSG(pass.create(tables, err), err);
        const ModuleInputs before = pass.module_inputs(kModule_multi_exposure);
        const float m[4] = {0.0f, -1.0f, 1.0f, 0.0f};
        CHECK(!pass.set_module_inputs("nope", "matrix", m, 4));             // unknown module
        CHECK(!pass.set_module_inputs(nullptr, "matrix", m, 4));
        CHECK(!pass.set_module_inputs("multi_exposure", "nope", m, 4));     // unknown input
        CHECK(!pass.set_module_inputs("multi_exposure", nullptr, m, 4));
        CHECK(!pass.set_module_inputs("multi_exposure", "matrix", m, 3));   // wrong length
        CHECK(!pass.set_module_inputs("multi_exposure", "matrix", m, 5));
        CHECK(!pass.set_module_inputs("multi_exposure", "ev_last", m, 2));
        CHECK(!pass.set_module_inputs("multi_exposure", "matrix", nullptr, 4));
        CHECK(!pass.set_module_inputs("adjacency", "matrix", m, 4));        // input of another module
        CHECK(std::memcmp(&before, &pass.module_inputs(kModule_multi_exposure), sizeof(ModuleInputs)) == 0);
        CHECK(pass.set_module_inputs("multi_exposure", "matrix", m, kInputSize_multi_exposure_matrix));
        const float* in = pass.module_inputs(kModule_multi_exposure).v;
        for (int i = 0; i < 4; ++i) CHECK(in[kInput_multi_exposure_matrix + i] == m[i]);
        const float ev = -0.5f;
        CHECK(pass.set_module_inputs("multi_exposure", "ev_others", &ev, 1));
        CHECK(in[kInput_multi_exposure_ev_others] == ev);
        CHECK(std::isnan(in[kInput_multi_exposure_ev_last]));  // neighbor unchanged
        // Remembered inputs (viewfinder, darkroom): the same check, replay into a new FilmPass
        ModuleInputStore store;
        CHECK(!store.set("multi_exposure", "nope", m, 4));
        CHECK(!store.set("multi_exposure", "matrix", m, 2));
        CHECK(store.set("multi_exposure", "matrix", m, 4));
        CHECK(store.set("multi_exposure", "ev_others", &ev, 1));
        FilmPass fresh(ctx);
        CHECK_MSG(fresh.create(tables, err), err);
        store.apply(fresh);
        CHECK(std::memcmp(&pass.module_inputs(kModule_multi_exposure), &fresh.module_inputs(kModule_multi_exposure),
                          sizeof(ModuleInputs)) == 0);
    }
    nlg::vk::destroy_context(ctx);
}

// Engine-owned inputs (Plan 4b, task 3; module.yaml set_by: engine): ModuleInputStore::set, which runs via the viewfinder,
// darkroom, C API and JNI, rejects them; inputs of the caller go through. FilmPass::set_module_inputs
// stays internal and unrestricted (bind_multi_exposure, TileBlurPrepass, viewfinder and development set via it).
TEST(film_module_inputs_engine_only_rejected) {
    using namespace nlg::preview;
    const float v[kModuleInputCount] = {};
    ModuleInputStore store;
    CHECK(!store.set("multi_exposure", "count", v, kInputSize_multi_exposure_count));
    CHECK(!store.set("multi_exposure", "image_px", v, kInputSize_multi_exposure_image_px));
    CHECK(!store.set("adjacency", "amount", v, kInputSize_adjacency_amount));
    CHECK(!store.set("multi_exposure", "size", v, 2));  // old name
    CHECK(store.set("multi_exposure", "ev_last", v, 1));
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    {
        PreviewTables tables;
        CHECK_MSG(load_from_directory(std::string(kRoot) + "warm400", tables, err), err);
        FilmPass pass(ctx);
        CHECK_MSG(pass.create(tables, err), err);
        const float n = 2.0f, px[2] = {640.0f, 480.0f};
        CHECK(pass.set_module_inputs("multi_exposure", "count", &n, 1));
        CHECK(pass.set_module_inputs("multi_exposure", "image_px", px, 2));
        CHECK(pass.module_inputs(kModule_multi_exposure).v[kInput_multi_exposure_count] == n);
        CHECK(pass.module_inputs(kModule_multi_exposure).v[kInput_multi_exposure_image_px + 1] == px[1]);
        // Viewfinder: also rejected via Viewfinder::set_module_inputs
        nlg::viewfinder::Viewfinder vf(ctx);
        CHECK(!vf.set_module_inputs("multi_exposure", "count", &n, 1));
        CHECK(vf.set_module_inputs("multi_exposure", "ev_last", &n, 1));
    }
    nlg::vk::destroy_context(ctx);
}

// Viewfinder values from module.yaml (without_hq, viewfinder_set; Plan 4b, task 3): for every entry from
// module_viewfinder_values the control after preview::without_hq or preview::viewfinder_settings is at the value from
// module.yaml, even if it was different before (set_module_param). Read via the control table.
TEST(viewfinder_settings_follow_module_yaml) {
    using namespace nlg::preview;
    int count = 0;
    const ModuleViewfinderValue* vals = module_viewfinder_values(&count);
    CHECK(count > 0);  // the fixed list is checked by lab/tests/test_gen_modules.py (test_module_viewfinder_values)
    for (int i = 0; i < count; ++i) {
        const ModuleViewfinderValue& e = vals[i];
        const std::string name = e.name;
        FilmSettings s;
        CHECK_MSG(set_module_param(s, name, e.value + 0.5f), name);
        const FilmSettings out = e.without_hq_only ? without_hq(s) : viewfinder_settings(s, true);
        bool found = false;
        float got = 0.0f;
#define NLG_READ_(n, qualified, c_field, p_field, def, inv) \
    if (name == qualified) {                                \
        found = true;                                       \
        got = out.p_field;                                  \
    }
        NLG_FILM_SETTINGS_FIELDS(NLG_READ_)
#undef NLG_READ_
        CHECK_MSG(found, name);
        CHECK_MSG(got == e.value, name + ": " + std::to_string(got) + " instead of " + std::to_string(e.value));
    }
}

// Standard card (Plan 4b, task 4): every live control of a module with ui: standard acts. "Far end" is the
// end of the range that is further from the default (also with a default at range.max). Per module
// first all its controls from standard_live_params stand at the far end at the same time; the image differs from the image with the
// default values (mean deviation linear > 1e-4). Then every control acts on its own: its change from the
// default to the far end changes the image, either with the other controls of the module at the default or at the far
// end. If both show nothing, all controls stand halfway to the far end and this one a quarter of the way: this covers
// periodic controls (angle 360 = 0) and controls whose effect the far end of another one hides. This way a control
// that acts only together with another one (hue only at strength > 0) does not fail. Without
// standard modules the list is empty and the test passes.
TEST(film_standard_modules_change_image) {
    using namespace nlg::preview;
    int count = 0;
    const StandardLiveParam* params = standard_live_params(&count);
    std::printf("    %d live controls with ui: standard\n", count);
    if (count == 0) return;
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    {
        const int w = 192, h = 128;
        // Gradient with bright patch and a green patch: edges, highlights and color for effects that act only there
        std::vector<float> input(size_t(w) * h * 3);
        for (int y = 0; y < h; ++y)
            for (int x = 0; x < w; ++x) {
                const bool spot = x > w / 2 && x < w / 2 + 24 && y > h / 3 && y < h / 3 + 24;
                // green patch (linear sRGB 0.05, 0.3, 0.05 in XYZ): for controls that act only on a color (infrared foliage)
                const bool green = x > w / 8 && x < w / 8 + 24 && y > 2 * h / 3 && y < 2 * h / 3 + 24;
                const float Y = spot ? 4.0f : 0.02f + 0.5f * float(x) / float(w);
                float* px = &input[(size_t(y) * w + x) * 3];
                px[0] = green ? 0.1369f : Y * 0.9505f;
                px[1] = green ? 0.2288f : Y;
                px[2] = green ? 0.0843f : Y * 1.089f;
            }
        PreviewTables tables;
        CHECK_MSG(load_from_directory(std::string(kRoot) + kSets[0], tables, err), err);
        FilmPass pass(ctx);
        CHECK_MSG(pass.create(tables, err), err);
        // Depth map of the scene, far at the top and near at the bottom. Every check runs without and with it: a control
        // passes if it acts in one of the two runs. Some act only with a depth map (depth_when, e.g.
        // motion_blur.parallax), others only without one (haze.horizon, which the depth replaces).
        const float depth[16] = {0.0f, 0.0f, 0.0f, 0.0f, 0.33f, 0.33f, 0.33f, 0.33f,
                                 0.67f, 0.67f, 0.67f, 0.67f, 1.0f, 1.0f, 1.0f, 1.0f};
        OffscreenRenderer r(ctx, pass);
        CHECK_MSG(r.set_input(input, w, h, err), err);
        // Two further frames of a burst (the input moved 8 and 16 px to the right) for the burst modes (trichrome,
        // docs/50 C1; sequence, #41 to #45); without the multiple exposure selected only they read them
        std::vector<std::vector<float>> burst(2, std::vector<float>(input.size()));
        for (int k = 1; k <= 2; ++k)
            for (int y = 0; y < h; ++y)
                for (int x = 0; x < w; ++x)
                    for (int c = 0; c < 3; ++c)
                        burst[size_t(k - 1)][(size_t(y) * w + x) * 3 + c] =
                            input[(size_t(y) * w + std::max(x - 8 * k, 0)) * 3 + c];
        for (const auto& frame : burst) CHECK_MSG(r.add_exposure(frame, w, h, err, 3), err);
        // Controls that only the capture reads (interval of the burst): no effect on the rendering by design
        const std::vector<std::string> capture_only = {"trichrome.interval_s"};
        // Light that a plate is missing: otherwise auto_exposure of collodion and sequence has nothing to do
        const float dim = 3.0f;
        for (const char* m : {"collodion", "sequence"}) CHECK(pass.set_module_inputs(m, "dim_ev", &dim, 1));
        auto render = [&](const FilmSettings& s) {
            pass.update(s);
            if (r.exposures_stale()) {  // sequence: the fold depends on its controls, like DarkroomSession
                r.clear_exposures();
                for (const auto& frame : burst) CHECK_MSG(r.add_exposure(frame, w, h, err, 3), err);
                pass.update(s);
            }
            std::vector<float> out;
            CHECK_MSG(r.render(out, err), err);
            return out;
        };
        FilmSettings base = pass.defaults();
        base.frame = 7;  // grain fixed
        base.um_per_px = 36000.0f / float(w);
        auto far = [](const StandardLiveParam& p) {
            return std::abs(p.max - p.def) >= std::abs(p.min - p.def) ? p.max : p.min;
        };
        auto mean_diff = [](const std::vector<float>& a, const std::vector<float>& b) {
            double d = 0.0;
            for (size_t k = 0; k < a.size() && k < b.size(); ++k) d += std::abs(double(a[k]) - b[k]);
            return d / double(std::max<size_t>(a.size(), 1));
        };
        // Controls per module (name up to the dot), in the order of the list
        std::vector<std::pair<std::string, std::vector<int>>> modules;
        for (int i = 0; i < count; ++i) {
            const std::string name = params[i].name;
            const std::string mod = name.substr(0, name.find('.'));
            if (modules.empty() || modules.back().first != mod) modules.push_back({mod, {}});
            modules.back().second.push_back(i);
        }
        std::vector<bool> acts(size_t(count), false);
        std::vector<std::string> module_acts;
        for (const bool with_depth : {false, true}) {
            CHECK_MSG(pass.set_scene_depth(with_depth ? depth : nullptr, 4, 4, err), err);
            std::printf("    -- %s depth map\n", with_depth ? "with" : "without");
            const std::vector<float> ref = render(base);
            for (const auto& [mod, idx] : modules) {
                FilmSettings all = base;
                for (int i : idx) CHECK_MSG(set_module_param(all, params[i].name, far(params[i])), params[i].name);
                const std::vector<float> all_out = render(all);
                const double d_all = mean_diff(all_out, ref);
                std::printf("    %s: all %zu controls at the far end, mean deviation %.2e\n", mod.c_str(), idx.size(),
                            d_all);
                if (d_all > 1e-4) module_acts.push_back(mod);
                for (int i : idx) {
                    const StandardLiveParam& p = params[i];
                    FilmSettings alone = base;
                    CHECK_MSG(set_module_param(alone, p.name, far(p)), p.name);
                    const double d_alone = mean_diff(render(alone), ref);
                    FilmSettings others = all;  // remaining controls at the far end, this one at the default
                    CHECK_MSG(set_module_param(others, p.name, p.def), p.name);
                    const double d_with = mean_diff(all_out, render(others));
                    std::printf("    %s = %g: alone %.2e, with the others at the far end %.2e\n", p.name, double(far(p)),
                                d_alone, d_with);
                    double d_mid = 0.0;
                    if (d_alone <= 1e-4 && d_with <= 1e-4) {
                        // Periodic controls (angle, hue: the far end 360 equals the default 0) and controls that act
                        // only when others are between their ends: all controls halfway to the far end, this one a
                        // quarter of the way against its default
                        auto toward = [&](const StandardLiveParam& q, float t) { return q.def + t * (far(q) - q.def); };
                        FilmSettings mid = base;
                        for (int j : idx) CHECK_MSG(set_module_param(mid, params[j].name, toward(params[j], 0.5f)),
                                                    params[j].name);
                        FilmSettings mid_def = mid;
                        CHECK_MSG(set_module_param(mid, p.name, toward(p, 0.25f)), p.name);
                        CHECK_MSG(set_module_param(mid_def, p.name, p.def), p.name);
                        d_mid = mean_diff(render(mid), render(mid_def));
                        std::printf("    %s = %g with the others halfway: %.2e\n", p.name, double(toward(p, 0.25f)),
                                    d_mid);
                        if (d_mid <= 1e-4) {
                            // Controls of the first kind of a module only (sequence.slit): the main control (first in
                            // the list) at its far end, the others at the default
                            FilmSettings on = base;
                            CHECK_MSG(set_module_param(on, params[idx[0]].name, far(params[idx[0]])), p.name);
                            FilmSettings on_far = on;
                            CHECK_MSG(set_module_param(on_far, p.name, far(p)), p.name);
                            d_mid = mean_diff(render(on_far), render(on));
                            std::printf("    %s = %g with the main control only: %.2e\n", p.name, double(far(p)), d_mid);
                        }
                    }
                    if (d_alone > 1e-4 || d_with > 1e-4 || d_mid > 1e-4) acts[size_t(i)] = true;
                }
            }
        }
        // A module acts if all its controls at the far end change the image, or one of its controls does: the far end
        // of one control can hide the effect (solarization.threshold 10 EV lies above the brightest patch)
        for (const auto& [mod, idx] : modules) {
            const bool any = std::any_of(idx.begin(), idx.end(), [&](int i) { return bool(acts[size_t(i)]); });
            CHECK_MSG(any || std::find(module_acts.begin(), module_acts.end(), mod) != module_acts.end(),
                      mod + ": no effect");
        }
        for (int i = 0; i < count; ++i)
            CHECK_MSG(acts[size_t(i)] || std::find(capture_only.begin(), capture_only.end(), params[i].name) !=
                                             capture_only.end(),
                      std::string(params[i].name) + ": no effect");
    }
    nlg::vk::destroy_context(ctx);
}

// Folded burst (module sequence, docs/50 #41 to #45): a still scene stays as it is, a change of the controls is reported
// as stale, switched off the image is the one without a burst, strips equal the whole image, and a later renderer on the
// same pass starts without the fold.
TEST(film_sequence_folds_burst) {
    using namespace nlg::preview;
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    {
        const int w = 192, h = 160;
        std::vector<std::vector<float>> scene(4, std::vector<float>(size_t(w) * h * 3));
        for (int k = 0; k < 4; ++k)
            for (int y = 0; y < h; ++y)
                for (int x = 0; x < w; ++x) {  // gradient with a bright bar that moves to the right
                    const bool bar = x >= 20 + 30 * k && x < 40 + 30 * k && y > 30 && y < 130;
                    const float Y = bar ? 2.0f : 0.02f + 0.2f * float(x) / float(w);
                    float* px = &scene[size_t(k)][(size_t(y) * w + x) * 3];
                    px[0] = Y * 0.9505f, px[1] = Y, px[2] = Y * 1.089f;
                }
        PreviewTables tables;
        CHECK_MSG(load_from_directory(std::string(kRoot) + kSets[0], tables, err), err);
        FilmPass pass(ctx);
        CHECK_MSG(pass.create(tables, err), err);
        FilmSettings off = pass.defaults();
        off.frame = 7;
        off.um_per_px = 36000.0f / float(w);
        auto worst = [](const std::vector<float>& a, const std::vector<float>& b) {
            double d = a.size() == b.size() ? 0.0 : 1e9;
            for (size_t i = 0; i < a.size() && i < b.size(); ++i) d = std::max(d, double(std::fabs(a[i] - b[i])));
            return d;
        };
        auto draw = [&](const FilmSettings& s, int tile_rows, bool still) {
            pass.update(s);
            OffscreenRenderer r(ctx, pass);
            r.set_tile_rows(tile_rows);
            CHECK_MSG(r.set_input(scene[0], w, h, err), err);
            for (int k = 1; k < 4; ++k) CHECK_MSG(r.add_exposure(scene[still ? 0 : size_t(k)], w, h, err, 4), err);
            CHECK(!r.exposures_stale());
            std::vector<float> out;
            CHECK_MSG(r.render(out, err), err);
            return out;
        };
        const std::vector<float> plain = draw(off, 0, false);
        for (int kind = 0; kind <= 4; ++kind) {
            FilmSettings on = off;
            CHECK(set_module_param(on, "sequence.interval_s", 0.1f) &&
                  set_module_param(on, "sequence.kind", float(kind)));
            const std::vector<float> whole = draw(on, 0, false);
            const double moved = worst(whole, plain), tiles = worst(draw(on, 48, false), whole);
            std::printf("    kind %d: against one frame %.3f, strips %.2e\n", kind, moved, tiles);
            CHECK(moved > 0.05 && tiles < 2e-3);
            if (kind == 0 || kind == 2) CHECK(worst(draw(on, 0, true), plain) < 2e-2);  // still scene
            // The pass outlives the renderer: no fold left
            CHECK(pass.module_inputs(kModule_sequence).v[kInput_sequence_folded] == 0.0f);
            OffscreenRenderer r(ctx, pass);
            pass.update(on);
            CHECK_MSG(r.set_input(scene[0], w, h, err), err);
            CHECK(!r.exposures_stale());  // nothing added yet
            for (int k = 1; k < 4; ++k) CHECK_MSG(r.add_exposure(scene[size_t(k)], w, h, err, 4), err);
            FilmSettings other = on;
            CHECK(set_module_param(other, "sequence.kind", float((kind + 1) % 5)));
            pass.update(other);
            CHECK(r.exposures_stale());
            pass.update(off);
            CHECK(r.exposures_stale());
            std::vector<float> out;
            CHECK_MSG(r.render(out, err), err);
            CHECK(worst(out, plain) == 0.0);  // switched off: the main frame alone
        }
    }
    nlg::vk::destroy_context(ctx);
}

// Viewfinder (Plan 4a, task 9): set inputs persist across a film change. Viewfinder::set_module_inputs before and
// after set_film; the new pass then has the remembered values, unset ones are at their default. Wrong names
// or lengths are rejected by the viewfinder without remembering anything.
TEST(viewfinder_module_inputs_survive_film_change) {
    using namespace nlg::preview;
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    {
        PreviewTables warm, cine;
        CHECK_MSG(load_from_directory(std::string(kRoot) + "warm400", warm, err), err);
        CHECK_MSG(load_from_directory(std::string(kRoot) + "cinemanight400", cine, err), err);
        nlg::viewfinder::Viewfinder vf(ctx);
        const float m[4] = {0.0f, -1.0f, 1.0f, 0.0f}, ev[1] = {0.5f};
        CHECK(vf.set_module_inputs("multi_exposure", "matrix", m, 4));  // before the first film
        CHECK(!vf.set_module_inputs("multi_exposure", "nope", m, 4));
        CHECK(!vf.set_module_inputs("multi_exposure", "shift", m, 4));
        CHECK_MSG(vf.set_film(&warm, err), err);
        CHECK(vf.set_module_inputs("multi_exposure", "ev_last", ev, 1));  // with film
        auto check = [&](const char* when) {
            const ModuleInputs in = vf.film_module_inputs(kModule_multi_exposure);
            bool ok = in.v[kInput_multi_exposure_ev_last] == ev[0] && std::isnan(in.v[kInput_multi_exposure_ev_others]);
            for (int i = 0; i < 4; ++i) ok = ok && in.v[kInput_multi_exposure_matrix + i] == m[i];
            for (int i = 0; i < 2; ++i) ok = ok && in.v[kInput_multi_exposure_shift + i] == 0.0f;
            CHECK_MSG(ok, when);
        };
        check("first film");
        CHECK_MSG(vf.set_film(&cine, err), err);
        check("after film change");
        CHECK_MSG(vf.set_film(&warm, err), err);
        check("after second film change");
    }
    nlg::vk::destroy_context(ctx);
}

// Defaults of the inputs (module.yaml inputs) are at their places after create(): multi_exposure ev_last/ev_others
// NaN (evEach), matrix identity, count, offset and size 0; adjacency amount 0; unassigned places 0. A second
// create() resets set values.
TEST(film_module_inputs_defaults_after_create) {
    using namespace nlg::preview;
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    {
        PreviewTables tables;
        CHECK_MSG(load_from_directory(std::string(kRoot) + "warm400", tables, err), err);
        FilmPass pass(ctx);
        auto check_defaults = [&] {
            const float* in = pass.module_inputs(kModule_multi_exposure).v;
            CHECK(in[kInput_multi_exposure_count] == 0.0f);
            CHECK(std::isnan(in[kInput_multi_exposure_ev_last]));
            CHECK(std::isnan(in[kInput_multi_exposure_ev_others]));
            const float id[4] = {1.0f, 0.0f, 0.0f, 1.0f};
            for (int i = 0; i < 4; ++i) CHECK(in[kInput_multi_exposure_matrix + i] == id[i]);
            for (int i = 0; i < 2; ++i) CHECK(in[kInput_multi_exposure_shift + i] == 0.0f);
            for (int i = 0; i < 2; ++i) CHECK(in[kInput_multi_exposure_image_px + i] == 0.0f);
            for (int i = kInput_multi_exposure_image_px + 2; i < kModuleInputCount; ++i) CHECK(in[i] == 0.0f);
            for (int i = 0; i < kModuleInputCount; ++i) CHECK(pass.module_inputs(kModule_adjacency).v[i] == 0.0f);
            // Inputs orientation (haze, ground_fog, light_rays, distortion, spirit_copy, dust): EXIF orientation 1
            // (upright) until the development or the viewfinder sets it
            const std::pair<int, int> upright[] = {{kModule_haze, kInput_haze_orientation},
                                                   {kModule_ground_fog, kInput_ground_fog_orientation},
                                                   {kModule_light_rays, kInput_light_rays_orientation},
                                                   {kModule_distortion, kInput_distortion_orientation},
                                                   {kModule_spirit_copy, kInput_spirit_copy_orientation},
                                                   {kModule_dust, kInput_dust_orientation}};
            for (int m = 0; m < kModuleCount; ++m) {
                if (m == kModule_multi_exposure) continue;
                for (int i = 0; i < kModuleInputCount; ++i) {
                    const bool one = std::find(std::begin(upright), std::end(upright), std::pair{m, i}) != std::end(upright);
                    CHECK(pass.module_inputs(m).v[i] == (one ? 1.0f : 0.0f));
                }
            }
        };
        CHECK_MSG(pass.create(tables, err), err);
        check_defaults();
        const float ev[1] = {0.0f}, a[3] = {1.0f, 1.0f, 1.0f};
        CHECK(pass.set_module_inputs("multi_exposure", "ev_last", ev, 1));
        CHECK(pass.set_module_inputs("adjacency", "amount", a, 3));
        CHECK_MSG(pass.create(tables, err), err);
        check_defaults();
    }
    nlg::vk::destroy_context(ctx);
}

// Releasing a module texture (view = VK_NULL_HANDLE): the placeholder is bound again and the module is off; the
// image is then equal to that with halation = 0. Afterwards the renderer destroys the prepass together with its image view without
// it still being in the set.
TEST(film_module_texture_null_unbinds) {
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    const int w = 400, h = 300;
    std::vector<float> input(size_t(w) * h * 3);
    for (int y = 0; y < h; ++y)
        for (int x = 0; x < w; ++x) {  // dark field with a bright square in the middle (halo around the edge)
            const bool hi = std::abs(x - w / 2) < 30 && std::abs(y - h / 2) < 30;
            const float Y = hi ? 40.0f : 0.02f;
            float* px = &input[(size_t(y) * w + x) * 3];
            px[0] = Y * 0.9505f;
            px[1] = Y;
            px[2] = Y * 1.089f;
        }
    {
        nlg::preview::PreviewTables tables;
        CHECK_MSG(nlg::preview::load_from_directory(std::string(kRoot) + "warm400", tables, err), err);
        CHECK_MSG(has_halation(tables), "warm400 without halation");
        nlg::preview::FilmPass pass(ctx);
        CHECK_MSG(pass.create(tables, err), err);
        nlg::preview::FilmSettings s = pass.defaults();
        s.grain = s.adjacency = s.bloom = 0.0f;
        std::vector<float> off, on, unbound;
        s.halation = 0.0f;
        pass.update(s);
        {
            nlg::preview::OffscreenRenderer r(ctx, pass);
            CHECK_MSG(r.set_input(input, w, h, err) && r.render(off, err), err);
        }
        s.halation = 1.0f;
        pass.update(s);
        {
            nlg::preview::OffscreenRenderer r(ctx, pass);  // prepass binds its image in set_input (prepare)
            CHECK_MSG(r.set_input(input, w, h, err) && r.render(on, err), err);
            CHECK(pass.set_module_texture("halation", VK_NULL_HANDLE, {}));
            // prepare rebinds only on a new size; the texture therefore stays released
            CHECK_MSG(r.render(unbound, err), err);
        }
        double diff_on = 0.0;
        for (size_t i = 0; i < on.size() && i < off.size(); ++i)
            diff_on = std::max(diff_on, double(std::fabs(on[i] - off[i])));
        std::printf("    Halation: largest deviation on versus off %.3g\n", diff_on);
        CHECK_MSG(diff_on > 1e-3, "halation has no effect in the test");
        CHECK_MSG(unbound == off, "released texture: image not equal to that without halation");
    }
    nlg::vk::destroy_context(ctx);
}

// Shared share of the color layers (docs/11 §3.5): on a gray field the color grain drops clearly, the spread
// per channel stays about the same (mirror of lab grain_cells.render_layer, mix)
TEST(film_shader_grain_layer_share_reduces_colour_grain) {
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    const int w = 256, h = 256;
    std::vector<float> input(size_t(w) * h * 3);
    for (size_t i = 0; i < input.size(); i += 3) {  // mid-gray (XYZ, D65)
        input[i] = 0.18f * 0.9505f;
        input[i + 1] = 0.18f;
        input[i + 2] = 0.18f * 1.089f;
    }
    double chroma[2] = {0, 0}, channel[2] = {0, 0};
    for (int k = 0; k < 2; ++k) {
        nlg::preview::PreviewTables tables;
        CHECK_MSG(nlg::preview::load_from_directory(std::string(kRoot) + kSets[0], tables, err), err);
        auto& grain = tables.modules[nlg::preview::kModule_grain];
        if (!grain.selected) {
            ::nlg::test::skip(std::string("no grain in ") + kSets[0]);
            nlg::vk::destroy_context(ctx);
            return;
        }
        grain.values[nlg::preview::kBaked_grain_layer_share] = k == 0 ? 0.0f : 0.7f;
        nlg::preview::FilmPass pass(ctx);
        CHECK_MSG(pass.create(tables, err), err);
        nlg::preview::FilmSettings s = pass.defaults();
        s.frame = 7;
        s.halation = s.adjacency = s.bloom = 0.0f;
        s.um_per_px = 8.8f;
        pass.update(s);
        std::vector<uint8_t> rgba;
        nlg::preview::OffscreenRenderer r(ctx, pass);
        CHECK_MSG(r.set_input(input, w, h, err) && r.render_rgba8(rgba, nullptr, err), err);
        double mean[3] = {0, 0, 0};
        const size_t n = size_t(w) * h;
        for (size_t i = 0; i < n; ++i)
            for (int c = 0; c < 3; ++c) mean[c] += rgba[i * 4 + c];
        for (double& m : mean) m /= double(n);
        double cs = 0.0, ss = 0.0;
        for (size_t i = 0; i < n; ++i) {
            double d[3], l = 0.0;
            for (int c = 0; c < 3; ++c) l += (d[c] = rgba[i * 4 + c] - mean[c]) / 3.0;
            for (int c = 0; c < 3; ++c) {
                cs += (d[c] - l) * (d[c] - l);
                ss += d[c] * d[c];
            }
        }
        chroma[k] = std::sqrt(cs / (3.0 * double(n)));
        channel[k] = std::sqrt(ss / (3.0 * double(n)));
    }
    std::printf("    Color grain %.2f → %.2f, per channel %.2f → %.2f (8 bit)\n", chroma[0], chroma[1], channel[0], channel[1]);
    CHECK(chroma[0] > 0.5);  // grain is on
    CHECK(chroma[1] < 0.7 * chroma[0]);
    CHECK(channel[1] > 0.8 * channel[0] && channel[1] < 1.4 * channel[0]);
    nlg::vk::destroy_context(ctx);
}

// Double exposure (docs/26): position and weighting from the adjustment (parse_adjust: multiEv, multiTransform). The
// earlier exposure (a bright patch) shifted 10 px to the right and weighted with −1 EV appears exactly there and
// as bright as the same patch with half light at the shifted position without weighting. Without reciprocity the
// exposure is linear in the light, so half weight is half light.
TEST(film_double_exposure_shift_and_weight) {
    const std::string dir = std::string(kRoot) + "pack_ref/warm400_neutral";
    if (!std::ifstream(dir + "/manifest.json")) {
        ::nlg::test::skip("pack is missing");
        return;
    }
    constexpr int W = 240, H = 160, X0 = 100, X1 = 120, Y0 = 70, Y1 = 90, kShift = 10;
    const float D65[3] = {0.9505f, 1.0f, 1.089f};
    auto field = [&](float bg, float y, int x0) {  // gray bg, within it a patch of brightness y from column x0
        std::vector<float> v(size_t(W) * H * 3);
        for (int r = 0; r < H; ++r)
            for (int x = 0; x < W; ++x)
                for (int c = 0; c < 3; ++c)
                    v[(size_t(r) * W + x) * 3 + c] =
                        D65[c] * (r >= Y0 && r < Y1 && x >= x0 && x < x0 + (X1 - X0) ? y : bg);
        return v;
    };
    nlg::preview::BakeOptions adj;
    std::string err;
    const std::string json = "{\"multiEv\": [0, -1], \"multiTransform\": [1, 0, 0, 1, " +
                             std::to_string(double(kShift) / W) + ", 0]}";
    CHECK_MSG(nlg::preview::parse_adjust(json, adj, err), err);
    CHECK(adj.multi_ev_last == 0.0 && adj.multi_ev_others == -1.0);
    nlg::vk::Context ctx;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    {
        nlg::preview::PreviewTables tables;
        CHECK_MSG(nlg::preview::load_from_directory(dir, tables, err), err);
        // Block multiple exposure selected, without intermittency: H = H₁ + weight · H₂ (evEach does not apply here, the
        // weighting is set; time 0 = like the first)
        auto& me = tables.modules[nlg::preview::kModule_multi_exposure];
        me.selected = true;
        me.values.assign(size_t(nlg::preview::kBakedSize_multi_exposure), 0.0f);
        me.values[nlg::preview::kBaked_multi_exposure_ev_each] = -1.0f;
        tables.has_reciprocity = false;     // exposure linear in the light
        nlg::preview::FilmPass pass(ctx);
        CHECK_MSG(pass.create(tables, err), err);
        nlg::preview::FilmSettings s = pass.defaults();
        s.grain = 0.0f;
        s.halation = 0.0f;   // no halo around the patch
        s.adjacency = 0.0f;  // no adjacency effects at the patch edge
        s.bloom = 0.0f;
        pass.update(s);
        auto render = [&](const std::vector<float>& extra, float ev_last, float ev_others, const float m[4], float tx,
                          float ty) {
            const float shift[2] = {tx, ty}, size[2] = {float(W), float(H)};
            CHECK(pass.set_module_inputs("multi_exposure", "ev_last", &ev_last, 1));
            CHECK(pass.set_module_inputs("multi_exposure", "ev_others", &ev_others, 1));
            CHECK(pass.set_module_inputs("multi_exposure", "matrix", m, 4));
            CHECK(pass.set_module_inputs("multi_exposure", "shift", shift, 2));
            CHECK(pass.set_module_inputs("multi_exposure", "image_px", size, 2));
            pass.update(s);
            nlg::preview::OffscreenRenderer r(ctx, pass);
            CHECK_MSG(r.set_input(field(0.05f, 0.05f, 0), W, H, err), err);
            CHECK_MSG(r.add_exposure(extra, W, H, err), err);
            std::vector<float> out;
            CHECK_MSG(r.render(out, err), err);
            return out;
        };
        const float m[4] = {float(adj.multi_m[0]), float(adj.multi_m[1]), float(adj.multi_m[2]), float(adj.multi_m[3])};
        const float id[4] = {1, 0, 0, 1};
        const auto shifted = render(field(0.0f, 0.4f, X0), float(adj.multi_ev_last), float(adj.multi_ev_others), m,
                                    float(adj.multi_t[0]), float(adj.multi_t[1]));
        const auto ref = render(field(0.0f, 0.2f, X0 + kShift), 0.0f, 0.0f, id, 0.0f, 0.0f);
        auto lum = [&](const std::vector<float>& o, int x, int y) {
            const float* p = &o[(size_t(y) * W + x) * 3];
            return 0.2126f * p[0] + 0.7152f * p[1] + 0.0722f * p[2];
        };
        const int ym = (Y0 + Y1) / 2;
        const int xm = X1 + kShift / 2;  // in the ghost image
        const float bg = lum(shifted, 30, ym), at = lum(shifted, xm, ym), want = lum(ref, xm, ym);
        const float left = lum(shifted, X0 + kShift / 2, ym);  // old position without shift: unexposed
        std::printf("    Background %.4f, ghost image %.4f (expected %.4f), old position %.4f\n", bg, at, want, left);
        CHECK(at > bg * 1.2f);                            // ghost image visible
        CHECK(std::fabs(at - want) < 0.01f * want);       // half brightness at the shifted position
        CHECK(std::fabs(left - bg) < 0.01f * bg);         // to the left of it no ghost image
        double worst = 0.0;                               // whole image like the reference
        for (size_t i = 0; i < shifted.size(); ++i) worst = std::max(worst, double(std::fabs(shifted[i] - ref[i])));
        std::printf("    largest deviation from the reference %.5f\n", worst);
        CHECK(worst < 0.01);
    }
    nlg::vk::destroy_context(ctx);
}

// Multiple exposure as a module (Plan 2b, task 2; Plan 4a, task 9): after FilmPass::create ev_last and
// ev_others are at their default NaN, and evEach of the block applies. A fresh FilmPass without a set weighting
// yields the golden image (case creative of the set warm400_doppel); NaN in both changes nothing, also after a
// set weighting, and NaN in one of the two suffices for "not set".
TEST(film_multi_balance_default_is_ev_each) {
    const std::string dir = std::string(kRoot) + "pack_ref/warm400_doppel";
    const std::string golden_path = std::string(kRoot) + "golden/warm400_doppel_creative.bin";
    nlg::json::Value info;
    std::string err;
    if (!nlg::test::read_json(dir + "/parity/parity.json", info, err) || !std::ifstream(golden_path)) {
        CHECK_MSG(false, "Parity data or golden image of warm400_doppel are missing");
        return;
    }
    const int h = static_cast<int>(info["shape"][0].num()), w = static_cast<int>(info["shape"][1].num());
    std::vector<float> input, golden;
    CHECK(read_floats(dir + "/parity/input.bin", input) && input.size() == size_t(w) * h * 3);
    CHECK(read_floats(golden_path, golden) && golden.size() == size_t(w) * h * 3);
    std::vector<std::vector<float>> extra;  // further exposures as in the golden test
    if (const auto* ex = info.find("exposures"))
        for (const auto& e : ex->array) {
            extra.emplace_back();
            CHECK(read_floats(dir + "/parity/" + e.str(), extra.back()));
        }
    CHECK(!extra.empty());
    nlg::vk::Context ctx;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    {
        nlg::preview::PreviewTables tables;
        CHECK_MSG(nlg::preview::load_from_directory(dir, tables, err), err);
        CHECK(tables.modules[nlg::preview::kModule_multi_exposure].selected);
        nlg::preview::FilmPass pass(ctx);
        CHECK_MSG(pass.create(tables, err), err);
        nlg::preview::FilmSettings s = pass.defaults();
        s.grain = 0.0f;  // as in the golden test
        auto render = [&] {
            pass.update(s);
            nlg::preview::OffscreenRenderer r(ctx, pass);
            std::vector<float> out;
            CHECK_MSG(r.set_input(input, w, h, err), err);
            for (const auto& e : extra) CHECK_MSG(r.add_exposure(e, w, h, err), err);
            CHECK_MSG(r.render(out, err), err);
            return out;
        };
        const std::vector<float> fresh = render();  // without set weighting
        double mean = 0.0;
        std::vector<double> de(fresh.size() / 3);
        for (size_t i = 0; i < de.size(); ++i) {
            double la[3], lb[3];
            to_lab(&golden[i * 3], la);
            to_lab(&fresh[i * 3], lb);
            de[i] = delta_e2000(la, lb);
            mean += de[i];
        }
        mean /= double(std::max<size_t>(de.size(), 1));
        std::sort(de.begin(), de.end());
        const double p95 = de.empty() ? 0.0 : de[de.size() * 95 / 100];
        std::printf("    without set weighting against golden: ΔE2000 mean %.4f  p95 %.4f\n", mean, p95);
        CHECK(mean <= 0.1 && p95 <= 0.3);
        const float nan = std::numeric_limits<float>::quiet_NaN();
        auto balance = [&](float ev_last, float ev_others) {
            CHECK(pass.set_module_inputs("multi_exposure", "ev_last", &ev_last, 1));
            CHECK(pass.set_module_inputs("multi_exposure", "ev_others", &ev_others, 1));
        };
        balance(nan, nan);
        CHECK(render() == fresh);  // NaN means "not set": evEach
        balance(0.0f, -1.0f);
        const std::vector<float> weighted = render();
        double effect = 0.0;
        for (size_t i = 0; i < fresh.size(); ++i) effect = std::max(effect, double(std::fabs(weighted[i] - fresh[i])));
        std::printf("    Weighting (0, −1) acts: %.3e\n", effect);
        CHECK(effect > 1e-3);
        balance(nan, 0.0f);  // one NaN suffices: not set
        CHECK(render() == fresh);
    }
    nlg::vk::destroy_context(ctx);
}

// Selectable modules (module.yaml selectable, Plan 3 from task 5) are off without a selection in the recipe: the pack warm400 ×
// neutral without blocks, all module textures bound (as after FilmPass::create), inputs and intermediate state empty;
// every selectable module with uniforms has [0].x = 0. With the first entry of its plugin from creative.json it is on
// ([0].x = 1). Modules of the bake site output (module_bake_table) bake on bwneutral400 × baryta-glossy, because toning and
// paper Sabattier need a black-and-white paper.
TEST(film_selectable_modules_off_by_default) {
    using namespace nlg::preview;
    const std::string packs = std::string(kRoot) + "packs";
    nlg::json::Value creative;
    std::string err;
    if (!nlg::test::read_json(packs + "/creative.json", creative, err)) {
        CHECK_MSG(false, "Pack of the lab data is missing: " + err);
        return;
    }
    Pack pack;
    CHECK_MSG(pack.open(packs, err), err);
    int count = 0;
    const ModuleInfo* mods = module_table(&count);
    std::vector<ModuleTextureState> textures(static_cast<size_t>(kModuleTextureCount));
    for (auto& t : textures) t.bound = true;
    std::vector<ModuleInputs> inputs(static_cast<size_t>(kModuleCount));
    std::vector<ModuleCache> caches(static_cast<size_t>(kModuleCount));
    auto first_x = [&](const PreviewTables& tables, const ModuleInfo& info) {
        const ModuleFrame frame{1.0f, 1.0f, false, tables.um_per_px, &tables, textures.data(), inputs.data(),
                                caches.data()};
        FilmSettings s;
        ModuleUbo ubo{};
        pack_modules(s, frame, ubo);
        return reinterpret_cast<const float(*)[4]>(&ubo)[info.ubo_offset_vec4][0];
    };
    PreviewTables plain;
    CHECK_MSG(pack.bake("warm400", "neutral", 5503.0, plain, err), err);
    std::set<std::string> checked;
    for (int i = 0; i < count; ++i) {
        const ModuleInfo& info = mods[i];
        if (!info.selectable || info.ubo_count_vec4 == 0) continue;
        CHECK_MSG(first_x(plain, info) == 0.0f, std::string(info.id) + ": on without selection");
        const nlg::json::Value* entry = nullptr;
        for (const auto& e : creative["modules"].array)
            if (!entry && info.plugin && e["plugin"].str() == info.plugin) entry = &e;
        CHECK_MSG(entry != nullptr, std::string(info.id) + ": no entry in creative.json");
        if (!entry) continue;
        BakeOptions options;
        options.modules = {(*entry)["id"].str()};
        PreviewTables chosen;
        // Bake site from the generated bake table: modules of the site output (dodge and burn, later toning and
        // paper Sabattier) bake on the black-and-white paper, the others on warm400 × neutral
        const ModuleBakeInfo* bake = generated_bake_table().by_module(i);
        const bool paper = bake && bake->site == BakeSite::Output;
        CHECK_MSG(paper ? pack.bake("bwneutral400", "baryta-glossy", 5503.0, chosen, err, options)
                        : pack.bake("warm400", "neutral", 5503.0, chosen, err, options),
                  err);
        CHECK_MSG(first_x(chosen, info) == 1.0f, std::string(info.id) + ": with " + options.modules[0] + " not on");
        std::printf("    %s: off without selection, on with %s\n", info.id, options.modules[0].c_str());
        checked.insert(info.id);
    }
    // Selectable from task 5: graduated filter and light leak, from task 6 multiple exposure and dodge and burn; the list grows
    // with the further tasks by itself
    for (const char* id : {"graduated", "light_leak", "multi_exposure", "dodge"})
        CHECK_MSG(checked.count(id) == 1, std::string(id) + ": not checked");
}

// Depth map of the scene (binding 18, scene_depth in film_common.glsl): without one the placeholder −1 applies (haze from
// the horizon); a near map keeps the haze thin, a far map (sky, depth 0) gives the most airlight; create() removes it.
TEST(film_scene_depth_drives_the_haze) {
    using namespace nlg::preview;
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    {
        PreviewTables tables;
        CHECK_MSG(load_from_directory(std::string(kRoot) + "warm400", tables, err), err);
        FilmPass pass(ctx);
        CHECK_MSG(pass.create(tables, err), err);
        CHECK(!pass.has_scene_depth());
        FilmSettings s = pass.defaults();
        CHECK(set_module_param(s, "haze.density", 0.3f));
        CHECK(set_module_param(s, "haze.airlight", 1.0f));
        CHECK(set_module_param(s, "grain.strength", 0.0f));
        pass.update(s);
        constexpr int w = 16, h = 16;
        std::vector<float> scene(size_t(w) * h * 3);
        for (size_t i = 0; i < scene.size(); i += 3) {  // grey 0.05 (XYZ of D65)
            scene[i] = 0.05f * 0.9505f;
            scene[i + 1] = 0.05f;
            scene[i + 2] = 0.05f * 1.089f;
        }
        auto mean_y = [&](const std::vector<float>* depth) {
            CHECK_MSG(pass.set_scene_depth(depth ? depth->data() : nullptr, 4, 4, err), err);
            pass.update(s);
            OffscreenRenderer r(ctx, pass);
            std::vector<float> out;
            CHECK_MSG(r.set_input(scene, w, h, err), err);
            CHECK_MSG(r.render(out, err), err);
            double sum = 0.0;
            for (size_t i = 0; i < out.size(); i += 3) sum += 0.2126 * out[i] + 0.7152 * out[i + 1] + 0.0722 * out[i + 2];
            return sum / double(w * h);
        };
        const std::vector<float> near(16, 1.0f), far(16, 0.0f);
        const double y_near = mean_y(&near);
        CHECK(pass.has_scene_depth());
        const double y_far = mean_y(&far);
        const double y_none = mean_y(nullptr);
        CHECK(!pass.has_scene_depth());
        CHECK_MSG(y_far > y_near * 1.2, "far " + std::to_string(y_far) + ", near " + std::to_string(y_near));
        CHECK(std::abs(y_none - y_near) > 1e-4);  // without a map the horizon model applies
        CHECK_MSG(pass.set_scene_depth(far.data(), 4, 4, err), err);
        CHECK_MSG(pass.create(tables, err), err);
        CHECK(!pass.has_scene_depth());
    }
    nlg::vk::destroy_context(ctx);
}

// FILM-06: one NaN and one very bright pixel (1e6, Inf in fp16) in the scene with halation on. The upload clamps them,
// so the blur of the prepasses does not spread NaN: away from the bad pixels the image stays as without them, and no
// pixel turns black where the clean image is bright.
TEST(film_shader_non_finite_pixel_stays_local) {
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    {
        const std::string dir = std::string(kRoot) + "pack_ref/warm400_aura";
        std::vector<float> input;
        CHECK(read_floats(dir + "/parity/input.bin", input));
        const int w = 454, h = 306;
        CHECK(input.size() == size_t(w) * h * 3);
        nlg::preview::PreviewTables tables;
        CHECK_MSG(nlg::preview::load_from_directory(dir, tables, err), err);
        CHECK(has_halation(tables));
        nlg::preview::FilmPass pass(ctx);
        CHECK_MSG(pass.create(tables, err), err);
        nlg::preview::FilmSettings s = pass.defaults();
        s.frame = 7;
        pass.update(s);
        auto render = [&](const std::vector<float>& in, std::vector<uint8_t>& out) {
            nlg::preview::OffscreenRenderer r(ctx, pass);
            CHECK_MSG(r.set_input(in, w, h, err) && r.render_rgba8(out, nullptr, err), err);
        };
        std::vector<uint8_t> clean, bad_nan, bad_bright;
        render(input, clean);
        const int nx = 120, ny = 100, bx = 330, by = 200;
        std::vector<float> in = input;
        for (int c = 0; c < 3; ++c) in[(size_t(ny) * w + nx) * 3 + c] = std::numeric_limits<float>::quiet_NaN();
        render(in, bad_nan);
        in = input;
        for (int c = 0; c < 3; ++c) in[(size_t(by) * w + bx) * 3 + c] = 1e6f;
        render(in, bad_bright);
        int worst = 0, black = 0;
        for (int y = 0; y < h; ++y)
            for (int x = 0; x < w; ++x) {
                const size_t i = (size_t(y) * w + x) * 4;
                const bool near_nan = std::abs(x - nx) <= 2 && std::abs(y - ny) <= 2;
                for (int c = 0; c < 3 && !near_nan; ++c)
                    worst = std::max(worst, std::abs(int(bad_nan[i + c]) - int(clean[i + c])));
                const bool bright = clean[i] + clean[i + 1] + clean[i + 2] > 30;
                if (bright && !(x == bx && y == by) && bad_bright[i] + bad_bright[i + 1] + bad_bright[i + 2] == 0) ++black;
            }
        std::printf("    NaN: max. deviation %d/255 away from the pixel; bright pixel: %d black pixels\n", worst, black);
        CHECK_MSG(worst <= 2, "NaN pixel spreads");
        CHECK_MSG(black == 0, "bright pixel turns its surroundings black");
    }
    nlg::vk::destroy_context(ctx);
}

// DEV-01 (docs/49): the prepasses (halation, adjacency effects, bloom) use the pixel size of the settings like the grain,
// not 36 mm on the long side of the input. A 120 mm format at the same pixel count gives a halo 36/120 as wide in pixels.
TEST(film_prepasses_follow_um_per_px) {
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    const int w = 400, h = 300, half = 30;
    std::vector<float> input(size_t(w) * h * 3);
    for (int y = 0; y < h; ++y)
        for (int x = 0; x < w; ++x) {  // dark field with a bright square in the middle
            const float Y = std::abs(x - w / 2) < half && std::abs(y - h / 2) < half ? 40.0f : 0.02f;
            float* px = &input[(size_t(y) * w + x) * 3];
            px[0] = Y * 0.9505f;
            px[1] = Y;
            px[2] = Y * 1.089f;
        }
    {
        nlg::preview::PreviewTables tables;
        CHECK_MSG(nlg::preview::load_from_directory(std::string(kRoot) + "warm400", tables, err), err);
        CHECK_MSG(has_halation(tables), "warm400 without halation");
        nlg::preview::FilmPass pass(ctx);
        CHECK_MSG(pass.create(tables, err), err);
        // Mean distance of the halo from the edge of the square, weighted by the added light (G)
        auto halo_width = [&](float um) {
            nlg::preview::FilmSettings s = pass.defaults();
            s.grain = s.adjacency = s.bloom = 0.0f;
            s.um_per_px = um;
            std::vector<float> off, on;
            for (float hal : {0.0f, 1.0f}) {
                s.halation = hal;
                pass.update(s);
                nlg::preview::OffscreenRenderer r(ctx, pass);
                CHECK_MSG(r.set_input(input, w, h, err) && r.render(hal > 0.0f ? on : off, err), err);
            }
            const double floor = double(on[1]) - double(off[1]);  // small constant offset far from the square
            double sum = 0.0, sum_d = 0.0;
            for (int y = 0; y < h; ++y)
                for (int x = 0; x < w; ++x) {
                    const int d = std::max(std::abs(x - w / 2), std::abs(y - h / 2)) - half;
                    if (d <= 0 || d > 60) continue;
                    const size_t i = (size_t(y) * w + x) * 3 + 1;
                    const double e = std::max(0.0, double(on[i]) - double(off[i]) - floor);
                    sum += e;
                    sum_d += e * d;
                }
            return sum > 0.0 ? sum_d / sum : 0.0;
        };
        const double w35 = halo_width(8.8f), w120 = halo_width(8.8f * 120.0f / 36.0f);
        std::printf("    halo width 36 mm %.2f px, 120 mm %.2f px, ratio %.3f (expected %.3f)\n", w35, w120,
                    w120 / w35, 36.0 / 120.0);
        CHECK_MSG(w35 > 1.0 && std::fabs(w120 / w35 - 36.0 / 120.0) < 0.1, std::to_string(w120 / w35));
    }
    nlg::vk::destroy_context(ctx);
}

// VF-14 (docs/49): with encode_srgb (viewfinder, 8-bit swapchain) the shader adds an ordered dither of ±0.5/255.
// A flat grey field: every 4 × 4 block holds 16 different steps around the undithered value, the mean stays.
TEST(film_shader_dithers_encoded_output) {
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    const int w = 64, h = 48;
    std::vector<float> input(size_t(w) * h * 3);
    for (size_t i = 0; i < size_t(w) * h; ++i) {
        input[i * 3] = 0.18f * 0.9505f;
        input[i * 3 + 1] = 0.18f;
        input[i * 3 + 2] = 0.18f * 1.089f;
    }
    {
        nlg::preview::PreviewTables tables;
        CHECK_MSG(nlg::preview::load_from_directory(std::string(kRoot) + "warm400", tables, err), err);
        nlg::preview::FilmPass pass(ctx);
        CHECK_MSG(pass.create(tables, err), err);
        nlg::preview::FilmSettings s = pass.defaults();
        s.grain = s.halation = s.adjacency = s.bloom = 0.0f;
        auto draw = [&](bool encode) {
            s.encode_srgb = encode;
            pass.update(s);
            nlg::preview::OffscreenRenderer r(ctx, pass);
            std::vector<float> out;
            CHECK_MSG(r.set_input(input, w, h, err) && r.render(out, err), err);
            return out;
        };
        const std::vector<float> lin = draw(false), enc = draw(true);
        double mean = 0.0, lo = 1e9, hi = -1e9;
        const size_t c = (size_t(h / 2) * w + w / 2) * 3 + 1;  // G in the middle, undithered reference
        const double ref = nlg::develop::encode_srgb(lin[c]);
        for (int y = 16; y < 32; ++y)
            for (int x = 16; x < 32; ++x) {
                const double d = (enc[(size_t(y) * w + x) * 3 + 1] - ref) * 255.0;
                mean += d / 256.0;
                lo = std::min(lo, d);
                hi = std::max(hi, d);
            }
        std::printf("    dither in code values: min %.3f, max %.3f, mean %.4f\n", lo, hi, mean);
        CHECK_MSG(lo < -0.4 && hi > 0.4 && hi - lo < 1.0 && std::fabs(mean) < 0.1, "dither");
    }
    nlg::vk::destroy_context(ctx);
}

// MOD-06 (docs/49): with position on, the earlier exposures are read bilinearly. A diagonal edge as the further
// exposure, rotated by 3° through the module, against the same edge rotated on the CPU (bilinear, the same inverse
// mapping) with position off. With the old texelFetch the edge pixels differ by up to a whole step.
TEST(film_multi_position_is_bilinear) {
    const std::string dir = std::string(kRoot) + "pack_ref/warm400_doppel";
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    {
        nlg::preview::PreviewTables tables;
        CHECK_MSG(nlg::preview::load_from_directory(dir, tables, err), err);
        nlg::preview::FilmPass pass(ctx);
        CHECK_MSG(pass.create(tables, err), err);
        nlg::preview::FilmSettings s = pass.defaults();
        s.grain = s.halation = s.adjacency = s.bloom = 0.0f;
        pass.update(s);
        const int w = 96, h = 64;
        std::vector<float> base(size_t(w) * h * 3), edge(base.size());
        for (int y = 0; y < h; ++y)
            for (int x = 0; x < w; ++x)
                for (int c = 0; c < 3; ++c) {
                    base[(size_t(y) * w + x) * 3 + c] = 0.01f;
                    edge[(size_t(y) * w + x) * 3 + c] = (x + 0.5f) - 0.5f * (y + 0.5f) > 30.0f ? 0.4f : 0.02f;
                }
        // Inverse mapping like stage.glsl: q = M⁻¹ (p − center) + center, texel centres at i + 0.5
        const float a = 3.0f * 3.14159265f / 180.0f, co = std::cos(a), si = std::sin(a);
        const float m[4] = {co, -si, si, co}, size[2] = {float(w), float(h)}, cx = 0.5f * w, cy = 0.5f * h;
        std::vector<float> rotated(base.size(), 0.0f);
        for (int y = 0; y < h; ++y)
            for (int x = 0; x < w; ++x) {
                const float dx = x + 0.5f - cx, dy = y + 0.5f - cy;
                const float qx = co * dx + si * dy + cx, qy = -si * dx + co * dy + cy;  // M⁻¹ = Mᵀ
                if (qx < 0.0f || qy < 0.0f || qx >= w || qy >= h) continue;
                const float fx = qx - 0.5f, fy = qy - 0.5f;
                const int x0 = int(std::floor(fx)), y0 = int(std::floor(fy));
                const float tx = fx - x0, ty = fy - y0;
                auto at = [&](int xx, int yy, int c) {
                    xx = std::clamp(xx, 0, w - 1);
                    yy = std::clamp(yy, 0, h - 1);
                    return edge[(size_t(yy) * w + xx) * 3 + c];
                };
                for (int c = 0; c < 3; ++c)
                    rotated[(size_t(y) * w + x) * 3 + c] =
                        (1 - ty) * ((1 - tx) * at(x0, y0, c) + tx * at(x0 + 1, y0, c)) +
                        ty * ((1 - tx) * at(x0, y0 + 1, c) + tx * at(x0 + 1, y0 + 1, c));
            }
        auto render = [&](const std::vector<float>& extra, const float* mat) {
            CHECK(pass.set_module_inputs("multi_exposure", "matrix", mat, 4));
            CHECK(pass.set_module_inputs("multi_exposure", "image_px", size, 2));
            pass.update(s);
            nlg::preview::OffscreenRenderer r(ctx, pass);
            std::vector<float> out;
            CHECK_MSG(r.set_input(base, w, h, err) && r.add_exposure(extra, w, h, err) && r.render(out, err), err);
            return out;
        };
        const float ident[4] = {1, 0, 0, 1};
        const std::vector<float> gpu = render(edge, m), cpu = render(rotated, ident);
        double worst = 0.0, range = 0.0;
        for (size_t i = 0; i < gpu.size() && gpu.size() == cpu.size(); ++i) {
            worst = std::max(worst, double(std::fabs(gpu[i] - cpu[i])));
            range = std::max(range, double(cpu[i]));
        }
        std::printf("    rotation 3°: largest difference to the CPU bilinear reference %.4f of %.4f\n", worst, range);
        CHECK(gpu.size() == cpu.size() && worst < 0.02 * range);
    }
    nlg::vk::destroy_context(ctx);
}

// VF-07 (docs/49): during a photo development the viewfinder records the prepasses only in every third image. The
// light sources (scene_optics, hook scene.source) replace the scene light, so they must still run in the images in
// between (FilmExtras::record with scene_only), else the film shows the old camera image. Six images like the
// viewfinder (all prepasses in image 0 and 3): counts the render passes per image with bloom and halation on.
TEST(scene_only_extras_still_record_scene_optics) {
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    {
        nlg::preview::PreviewTables tables;
        CHECK_MSG(nlg::preview::load_from_directory(std::string(kRoot) + "warm400", tables, err), err);
        CHECK_MSG(has_halation(tables), "warm400 without halation");
        const uint32_t w = 454, h = 306;
        nlg::vk::Image input;
        CHECK_MSG(nlg::vk::create_image(ctx, nlg::vk::ImageKind::Tex2D, VK_FORMAT_R16G16B16A16_SFLOAT, w, h, 1,
                                        VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT, input, err), err);
        std::vector<uint16_t> px(size_t(w) * h * 4, nlg::preview::float_to_half(0.5f));
        CHECK_MSG(nlg::vk::upload_image(ctx, input, px.data(), px.size() * 2, err), err);
        VkSamplerCreateInfo sci{VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO};
        sci.magFilter = sci.minFilter = VK_FILTER_LINEAR;
        sci.addressModeU = sci.addressModeV = sci.addressModeW = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
        VkSampler sampler = VK_NULL_HANDLE;
        CHECK(vkCreateSampler(ctx.device, &sci, nullptr, &sampler) == VK_SUCCESS);
        VkDescriptorSetLayoutBinding b{0, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK_SHADER_STAGE_FRAGMENT_BIT,
                                       nullptr};
        VkDescriptorSetLayoutCreateInfo dl{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO};
        dl.bindingCount = 1;
        dl.pBindings = &b;
        VkDescriptorSetLayout layout = VK_NULL_HANDLE;
        CHECK(vkCreateDescriptorSetLayout(ctx.device, &dl, nullptr, &layout) == VK_SUCCESS);
        VkDescriptorPoolSize ps{VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1};
        VkDescriptorPoolCreateInfo dp{VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO};
        dp.maxSets = 1;
        dp.poolSizeCount = 1;
        dp.pPoolSizes = &ps;
        VkDescriptorPool pool = VK_NULL_HANDLE;
        CHECK(vkCreateDescriptorPool(ctx.device, &dp, nullptr, &pool) == VK_SUCCESS);
        VkDescriptorSetAllocateInfo ai{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO};
        ai.descriptorPool = pool;
        ai.descriptorSetCount = 1;
        ai.pSetLayouts = &layout;
        VkDescriptorSet set = VK_NULL_HANDLE;
        CHECK(vkAllocateDescriptorSets(ctx.device, &ai, &set) == VK_SUCCESS);
        VkDescriptorImageInfo ii{sampler, input.view, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
        VkWriteDescriptorSet wd{VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET};
        wd.dstSet = set;
        wd.descriptorCount = 1;
        wd.descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
        wd.pImageInfo = &ii;
        vkUpdateDescriptorSets(ctx.device, 1, &wd, 0, nullptr);
        {
            nlg::preview::FilmPass pass(ctx);
            CHECK_MSG(pass.create(tables, err), err);
            nlg::preview::FilmExtras extras(ctx, pass);  // no set_viewfinder: halation would skip images itself
            nlg::preview::FilmSettings s = pass.defaults();
            s.bloom = 1.0f;  // scene_optics on (warm400 has no light source blocks)
            const float push[8] = {1, 0, 0, 0, 0, 1, 0, 0};
            // Render passes of one record call (end_pass calls the splitter after every pass)
            auto passes = [&](bool scene_only) {
                int n = 0;
                nlg::preview::PassSplit split;
                split.user = &n;
                split.split = [](void* user) { return ++*static_cast<int*>(user), true; };
                nlg::vk::OneShot job(ctx);
                VkCommandBuffer cmd = job.begin(err);
                CHECK_MSG(cmd != VK_NULL_HANDLE, err);
                {
                    nlg::preview::ScopedPassSplit scope(&split);
                    CHECK_MSG(extras.record(cmd, layout, set, push, err, scene_only), err);
                }
                CHECK_MSG(job.submit_and_wait(err), err);
                return n;
            };
            s.halation = 0.0f;  // only the light sources
            pass.update(s);
            CHECK_MSG(extras.prepare(w, h, 5.0f, err), err);
            const int optics = passes(false);
            s.halation = 1.0f;
            pass.update(s);
            CHECK_MSG(extras.prepare(w, h, 5.0f, err), err);
            std::vector<int> per_image;
            for (int i = 0; i < 6; ++i) per_image.push_back(passes(i % 3 != 0));
            std::printf("    Render passes: light sources alone %d; per image %d %d %d %d %d %d\n", optics,
                        per_image[0], per_image[1], per_image[2], per_image[3], per_image[4], per_image[5]);
            CHECK(optics > 0);
            for (int i = 0; i < 6; ++i) CHECK(i % 3 == 0 ? per_image[i] > optics : per_image[i] == optics);
        }
        vkDestroyDescriptorPool(ctx.device, pool, nullptr);
        vkDestroyDescriptorSetLayout(ctx.device, layout, nullptr);
        vkDestroySampler(ctx.device, sampler, nullptr);
        nlg::vk::destroy_image(ctx, input);
    }
    nlg::vk::destroy_context(ctx);
}

// docs/49 MOD-14: a pipeline specialized to the modules that are on (constants NLG_ON_<id>) draws the same image as the
// generic pipeline with all modules, also when the prepasses switch modules on at draw time (light sources, halation,
// adjacency effects). The compiler may reorder arithmetic: allow a few fp16 steps.
TEST(film_specialized_pipeline_matches_generic) {
    nlg::vk::Context ctx;
    std::string err;
    CHECK_MSG(nlg::vk::create_context(ctx, err, {true}), err);
    const std::string dir = std::string(kRoot) + "pack_ref/warm400_aura";
    std::vector<float> input;
    nlg::preview::PreviewTables tables;
    if (!read_floats(dir + "/parity/input.bin", input) || !nlg::preview::load_from_directory(dir, tables, err)) {
        ::nlg::test::skip("warm400_aura is missing");
        nlg::vk::destroy_context(ctx);
        return;
    }
    const int w = 454, h = 306;
    for (int c = 0; c < 2; ++c) {
        nlg::preview::FilmPass pass(ctx);
        CHECK_MSG(pass.create(tables, err), err);
        nlg::preview::FilmSettings s = pass.defaults();
        s.um_per_px = 5.0f;
        s.frame = 0;
        if (c == 1) {  // many modules on
            s.vignette_ev = -1.5f;
            s.lateral_ca = 20.0f;
            s.bloom = 0.5f;
            s.split_shadow = 0.8f;
            s.split_high = 0.6f;
            s.fringe = 0.8f;
            s.misreg_r_x_um = 8.0f;
            s.fade = 0.6f;
            s.dust = 0.8f;
            s.highlights = 2.0f;
            s.matte = 0.5f;
            s.grain = 1.0f;
        }
        pass.update(s);
        std::vector<float> out[2];
        for (int k = 0; k < 2; ++k) {
            nlg::preview::OffscreenRenderer r(ctx, pass);
            r.set_specialize(k == 1);
            CHECK_MSG(r.set_input(input, w, h, err) && r.render(out[k], err), err);
        }
        int on = 0;
        for (VkBool32 b : pass.modules_on()) on += b ? 1 : 0;
        double mx = 0.0;
        for (size_t i = 0; i < out[0].size(); ++i) mx = std::max(mx, double(std::abs(out[0][i] - out[1][i])));
        std::printf("    case %d: %d modules on, largest difference %.3g\n", c, on, mx);
        CHECK(out[0].size() == out[1].size() && !out[0].empty());
        CHECK_MSG(on >= (c == 1 ? 10 : 2), "too few modules on: the case does not test the specialization");
        CHECK_MSG(mx <= 2e-3, "specialized pipeline differs from the generic one");
    }
    nlg::vk::destroy_context(ctx);
}
