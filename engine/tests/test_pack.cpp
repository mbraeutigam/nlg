// Baking on the device (docs/12 §5): tables from the preset pack against the lab reference (nlglab pack-bake).
#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <cstring>
#include <functional>
#include <map>
#include <vector>
#include <filesystem>
#include <fstream>
#include <iterator>
#include <limits>

#include "film/film_settings_convert.h"
#include "film/creative.h"
#include "film/module_bake.h"
#include "film/pack.h"
#include "util/json.h"
#include "nlg_test.h"

using namespace nlg::preview;

static const char* kPackDir = "/data/local/tmp/nlg_data/packs";
static const char* kRefDir = "/data/local/tmp/nlg_data/pack_ref";

TEST(float_to_half_rounds_like_numpy) {
    CHECK(float_to_half(1.0f) == 0x3C00);
    CHECK(float_to_half(-2.0f) == 0xC000);
    CHECK(float_to_half(65504.0f) == 0x7BFF);
    CHECK(float_to_half(1e6f) == 0x7C00);
    CHECK(float_to_half(5.96046448e-8f) == 0x0001);
    CHECK(float_to_half(1.0f + 1.0f / 2048.0f) == 0x3C00);  // tie → even
    CHECK(float_to_half(1.0f + 3.0f / 2048.0f) == 0x3C02);
    for (float f : {0.1f, -3.7f, 123.456f, 1e-5f, -0.0007f}) CHECK(std::fabs(half_to_float(float_to_half(f)) - f) <= std::fabs(f) * 1e-3f + 1e-7f);
}

// The fast conversion of whole pixels yields the same bits as float_to_half per channel (all numbers except NaN)
TEST(xyz_to_half_rgba_matches_scalar) {
    std::vector<float> xyz;
    for (float v : {0.0f, -0.0f, 1.0f, -1.0f, 65504.0f, 65520.0f, 1e9f, -1e9f, 5.9604645e-8f, 2.9802322e-8f, 2.98e-8f,
                    3.0e-8f, 6.1e-5f, 6.1035156e-5f, 0.18f, 1.00048828125f, 1.000244140625f, 1.0007324f,
                    std::numeric_limits<float>::quiet_NaN(), std::numeric_limits<float>::infinity(),
                    -std::numeric_limits<float>::infinity(), 1e6f})
        xyz.push_back(v);
    uint32_t seed = 2024;
    while (xyz.size() < 3 * 50000) {
        seed = seed * 1664525u + 1013904223u;
        uint32_t u = seed;
        if (((u >> 23) & 0xFF) == 0xFF) u &= ~0x00800000u;  // no Inf/NaN
        if (xyz.size() % 2) u = (u & 0x807FFFFFu) | ((100u + (seed >> 9) % 40u) << 23);  // range around 1 (2^−27 … 2^12)
        float f;
        std::memcpy(&f, &u, 4);
        xyz.push_back(f);
    }
    xyz.resize(xyz.size() / 3 * 3);
    const size_t n = xyz.size() / 3;
    std::vector<uint16_t> fast(n * 4, 0);
    nlg::preview::xyz_to_half_rgba(xyz.data(), fast.data(), n);
    // Expected: float_to_half after the guard of FILM-06 (NaN → 0, clamp to ±65504)
    auto guarded = [](float v) { return v == v ? std::clamp(v, -65504.0f, 65504.0f) : 0.0f; };
    size_t wrong = 0;
    for (size_t i = 0; i < n; ++i) {
        for (int c = 0; c < 3; ++c) wrong += fast[i * 4 + c] != nlg::preview::float_to_half(guarded(xyz[i * 3 + c]));
        wrong += fast[i * 4 + 3] != nlg::preview::float_to_half(1.0f);
    }
    CHECK(wrong == 0);
}

namespace {

double max_rel_diff(const Table& a, const Table& b) {
    double worst = 0.0;
    for (size_t i = 0; i < a.data.size(); ++i) {
        const double x = half_to_float(a.data[i]), y = half_to_float(b.data[i]);
        worst = std::max(worst, std::fabs(x - y) / std::max(1.0, std::fabs(y)));
    }
    return worst;
}

// Film data of halation, adjacency effects and grain (block modules, Plan 5b): selected equal, baked values equal to tol
// relatively
void compare_film_modules(const std::string& name, const PreviewTables& dev, const PreviewTables& ref, float tol) {
    for (int k : {kModule_halation, kModule_adjacency, kModule_grain}) {
        const ModuleBaked& d = dev.modules[size_t(k)];
        const ModuleBaked& r = ref.modules[size_t(k)];
        const std::string what = name + ": module " + std::to_string(k);
        CHECK_MSG(d.selected == r.selected && d.values.size() == r.values.size(), what + " selected/size");
        if (d.values.size() != r.values.size()) continue;
        for (size_t i = 0; i < d.values.size(); ++i)
            CHECK_MSG(std::fabs(d.values[i] - r.values[i]) <= tol * std::max(1.0f, std::fabs(r.values[i])),
                      what + " value " + std::to_string(i));
    }
}

void compare_case(const std::string& name, const std::string& film, const std::string& output, double cct,
                  const BakeOptions& options = {}) {
    const std::string ref_dir = std::string(kRefDir) + "/" + name;
    if (!std::ifstream(ref_dir + "/manifest.json")) {
        ::nlg::test::skip(ref_dir + " is missing");
        return;
    }
    Pack pack;
    std::string err;
    CHECK_MSG(pack.open(kPackDir, err), err);
    PreviewTables dev, ref;
    const auto t0 = std::chrono::steady_clock::now();
    CHECK_MSG(pack.bake(film, output, cct, dev, err, options), err);
    std::printf("    %s baked in %.0f ms\n", name.c_str(),
                std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count());
    CHECK_MSG(load_from_directory(ref_dir, ref, err), err);
    CHECK(dev.kind == ref.kind);
    auto near = [](float a, float b) { return std::fabs(a - b) <= 1e-4f * std::max(1.0f, std::fabs(b)); };
    for (int i = 0; i < 9; ++i) CHECK(near(dev.scene_to_model_rgb[i], ref.scene_to_model_rgb[i]));
    CHECK(near(dev.h_white, ref.h_white));
    for (int k = 0; k < 3; ++k) {
        CHECK_MSG(near(dev.amount_max[k], ref.amount_max[k]), name + " amount_max");
        CHECK_MSG(near(dev.mod_shift[k], ref.mod_shift[k]) && near(dev.mod_gain[k], ref.mod_gain[k]) &&
                      near(dev.mod_fog[k], ref.mod_fog[k]),
                  name + " aging");
    }
    CHECK(near(dev.paper_times[0], ref.paper_times[0]) && near(dev.paper_times[1], ref.paper_times[1]));
    CHECK(near(dev.paper_auto_scale, ref.paper_auto_scale));
    for (int k = 0; k < 3; ++k) CHECK(near(dev.print_amount_max[k], ref.print_amount_max[k]));
    // reciprocity; halation, adjacency effects and grain in the block modules (also after group transfer and changed
    // Werten)
    CHECK_MSG(dev.has_reciprocity == ref.has_reciprocity && near(dev.recip_amount, ref.recip_amount),
              name + ": reciprocity");
    CHECK_MSG(near(dev.um_per_px, ref.um_per_px), name + ": µm per pixel");
    compare_film_modules(name, dev, ref, 1e-4);
    for (const auto& [tname, t] : ref.tables) {
        const Table* d = dev.table(tname);
        CHECK_MSG(d != nullptr, name + ": table " + tname + " is missing");
        if (!d) continue;
        CHECK_MSG(d->shape == t.shape, name + ": shape of " + tname);
        if (d->shape != t.shape) continue;
        const double diff = max_rel_diff(*d, t);
        std::printf("    %s %s: max. deviation %.2e\n", name.c_str(), tname.c_str(), diff);
        CHECK_MSG(diff <= 4e-3, name + ": " + tname);  // fp16 has ~1e-3 relative resolution
    }
    CHECK(dev.tables.size() == ref.tables.size());
}

}  // namespace

TEST(pack_illuminant_daylight_and_tungsten) {
    Pack pack;
    std::string err;
    if (!std::ifstream(std::string(kPackDir) + "/index.json")) {
        ::nlg::test::skip("pack is missing");
        return;
    }
    CHECK_MSG(pack.open(kPackDir, err), err);
    for (double cct : {3200.0, 5503.0, 6504.0}) {
        const auto sd = pack.illuminant_from_cct(cct);
        CHECK(sd.size() == 81);
        // Warmer light: more red than blue
        if (cct < 4000) CHECK(sd[70] > sd[10] * 3.0);
        else CHECK(sd[70] < sd[20] * 1.5);
    }
}

TEST(pack_bake_scan_matches_lab) { compare_case("warm400_neutral", "warm400", "neutral", 5503.0); }
TEST(pack_bake_print_matches_lab) { compare_case("cinemanight400_cinema", "cinemanight400", "cinema", 3200.0); }
TEST(pack_bake_projection_matches_lab) { compare_case("teal100_lighttable", "teal100", "lighttable", 5503.0); }
TEST(pack_bake_paper_matches_lab) { compare_case("bwneutral400_baryt", "bwneutral400", "baryta-glossy", 5503.0); }
TEST(pack_bake_color_paper_matches_lab) { compare_case("warm400_abzug", "warm400", "print-glossy", 5503.0); }
TEST(pack_bake_neutral_matches_lab) {  // film "Standard" (docs/45): inversion of the curves, matrix to sRGB, bloom from the factory
    compare_case("standard_farbtreu", "standard", "farbtreu", 3200.0);
    compare_case("standard_farbtreu_kalt", "standard", "farbtreu", 7500.0);
    Pack pack;
    std::string err;
    CHECK_MSG(pack.open(kPackDir, err), err);
    PreviewTables t, ref;
    CHECK_MSG(pack.bake("standard", "farbtreu", 3200.0, t, err), err);
    CHECK(t.kind == OutputKind::Neutral &&
          (t.setting_defaults ==
           std::vector<std::pair<std::string, float>>{{"scene_optics.bloom", 0.1f}, {"scene_optics.bloom_neutral", 1.0f}}));
    // White of the scene light (neutral bloom): 3200 K warm, Y = 1
    CHECK(t.scene_white_xyz[1] == 1.0f && t.scene_white_xyz[0] > 1.05f && t.scene_white_xyz[2] < 0.6f);
    CHECK(std::fabs(t.neutral_mid_grey - 0.18f) < 1e-6f);
    if (load_from_directory(std::string(kRefDir) + "/standard_farbtreu", ref, err))
        for (int i = 0; i < 9; ++i)
            CHECK_MSG(std::fabs(t.neutral_to_rgb[i] - ref.neutral_to_rgb[i]) <= 1e-4f * std::max(1.0f, std::fabs(ref.neutral_to_rgb[i])),
                      "Matrix to sRGB");
    CHECK(!pack.bake("standard", "neutral", 5503.0, t, err));  // without dyes no scan
}

static BakeOptions creative_options(std::vector<std::string> filters, std::string aging, bool cross = false) {
    BakeOptions o;
    o.cross = cross;
    o.filters = std::move(filters);
    o.aging = std::move(aging);
    return o;
}

TEST(pack_bake_filters_match_lab) {
    compare_case("bwneutral400_rot", "bwneutral400", "neutral", 5503.0, creative_options({"rot"}, ""));
    compare_case("warm400_warm_nd", "warm400", "neutral", 5503.0, creative_options({"warm112", "grau-nd8"}, ""));
    compare_case("warm400_didym", "warm400", "neutral", 5503.0, creative_options({"didym"}, ""));  // own curve
}

TEST(pack_bake_aging_matches_lab) {
    compare_case("warm400_zimmer10", "warm400", "neutral", 5503.0, creative_options({}, "zimmer10"));
    compare_case("teal100_dachboden20", "teal100", "lighttable", 5503.0, creative_options({}, "dachboden20"));
    compare_case("cinemanight400_gruen_alt", "cinemanight400", "cinema", 3200.0, creative_options({"gruen"}, "handschuhfach3"));
}

TEST(pack_lists_creative_presets) {
    if (!std::ifstream(std::string(kPackDir) + "/creative.json")) {
        ::nlg::test::skip("creative.json is missing");
        return;
    }
    Pack pack;
    std::string err;
    CHECK_MSG(pack.open(kPackDir, err), err);
    PreviewTables t;
    CHECK(!pack.bake("warm400", "neutral", 5503.0, t, err, creative_options({"gibtsnicht"}, "")));
}

TEST(pack_bake_cross_matches_lab) {
    compare_case("teal100_cross_scan", "teal100", "neutral", 5503.0, creative_options({}, "", true));
    compare_case("teal100_cross_cinema", "teal100", "cinema", 5503.0, creative_options({}, "", true));
    compare_case("warm400_cross_alt", "warm400", "lighttable", 5503.0, creative_options({}, "zimmer10", true));
}

TEST(pack_cross_outputs) {
    if (!std::ifstream(std::string(kPackDir) + "/index.json")) SKIP(std::string(kPackDir) + "/index.json is missing");
    Pack pack;
    std::string err;
    CHECK_MSG(pack.open(kPackDir, err), err);
    PreviewTables t;
    CHECK(!pack.bake("warm400", "neutral", 5503.0, t, err, creative_options({}, "", true)));  // not crossed calibrated
}

TEST(pack_lens_defaults_color_only) {  // factory lateral CA for color films, not for B&W (docs/33 §3.1)
    if (!std::ifstream(std::string(kPackDir) + "/index.json")) SKIP(std::string(kPackDir) + "/index.json is missing");
    Pack pack;
    std::string err;
    CHECK_MSG(pack.open(kPackDir, err), err);
    PreviewTables c, bw;
    CHECK_MSG(pack.bake("warm400", "neutral", 5503.0, c, err), err);
    CHECK_MSG(pack.bake("bwneutral400", "baryta-glossy", 5503.0, bw, err), err);
    using Defaults = std::vector<std::pair<std::string, float>>;
    // Achromat, graduated filter half 1st/3rd order
    CHECK((c.setting_defaults == Defaults{{"lateral_ca.strength", 12.0f}, {"lateral_ca.center", 0.03f},
                                          {"lateral_ca.type", 1.0f}, {"lateral_ca.profile", 0.5f},
                                          {"scene_optics.bloom", 0.1f}, {"scene_optics.bloom_neutral", 1.0f}}));
    CHECK(c.layer_weights.size() == 243);
    // B&W: without lateral CA, halation off from the factory
    CHECK((bw.setting_defaults ==
           Defaults{{"halation.strength", 0.0f}, {"scene_optics.bloom", 0.1f}, {"scene_optics.bloom_neutral", 1.0f}}));
}

// Factory settings from film.json "defaults" land generically on FilmSettings; keep today's values per film
TEST(pack_defaults_applied_to_settings) {
    if (!std::ifstream(std::string(kPackDir) + "/index.json")) SKIP(std::string(kPackDir) + "/index.json is missing");
    Pack pack;
    std::string err;
    CHECK_MSG(pack.open(kPackDir, err), err);
    PreviewTables t;
    CHECK_MSG(pack.bake("warm400", "neutral", 5503.0, t, err), err);
    FilmSettings s;
    for (const auto& [name, value] : t.setting_defaults) CHECK(nlg::core::set_setting(s, name, value));
    CHECK(s.lateral_ca == 12.0f && s.lateral_ca_center == 0.03f && s.lateral_ca_type == 1.0f &&
          s.lateral_ca_profile == 0.5f);
    CHECK(s.lateral_ca_color_inner == 0.75f && s.lateral_ca_color_outer == 0.66f && s.bloom == 0.1f);
    CHECK(s.halation == 1.0f && s.adjacency == 1.0f && s.grain == 1.0f);
    CHECK_MSG(pack.bake("bwneutral400", "baryta-glossy", 5503.0, t, err), err);
    FilmSettings bw;
    for (const auto& [name, value] : t.setting_defaults) CHECK(nlg::core::set_setting(bw, name, value));
    CHECK(bw.halation == 0.0f && bw.adjacency == 1.0f && bw.lateral_ca == 0.0f && bw.lateral_ca_profile == 1.0f);
}

// film.json "defaults" with qualified names (<module>.<control>): new name → setting_defaults, old name (control
// in Kotlin) or unknown name → error with film and name, no reading backwards
TEST(pack_film_defaults_use_names) {
    using nlg::json::Value;
    auto parse = [](const char* text) {
        Value v;
        std::string e;
        nlg::json::parse(text, v, e);
        return v;
    };
    std::vector<std::pair<std::string, float>> out;
    std::string err;
    CHECK_MSG(read_film_defaults(parse(R"({"defaults": {"lateral_ca.strength": 12, "scene_optics.bloom": 0.1}})"),
                                 "warm400", out, err),
              err);
    CHECK((out == std::vector<std::pair<std::string, float>>{{"lateral_ca.strength", 12.0f}, {"scene_optics.bloom", 0.1f}}));
    out.clear();
    CHECK_MSG(read_film_defaults(parse(R"({"id": "x"})"), "warm400", out, err), err);  // without "defaults": nothing
    CHECK(out.empty());
    CHECK(!read_film_defaults(parse(R"({"defaults": {"lateralCa": 12}})"), "warm400", out, err));
    CHECK_MSG(err == "Film warm400: unknown factory setting lateralCa", err);
    CHECK(!read_film_defaults(parse(R"({"defaults": {"halation": 0}})"), "bwneutral400", out, err));
    CHECK_MSG(err == "Film bwneutral400: unknown factory setting halation", err);
    CHECK(!read_film_defaults(parse(R"({"defaults": {"scene_optics.bloom": "hell"}})"), "warm400", out, err));
    CHECK_MSG(err == "Film warm400: factory setting scene_optics.bloom is not a number", err);
    // Every name sets its control (factory setting on FilmSettings)
    FilmSettings s;
    CHECK(nlg::core::set_setting(s, "lateral_ca.strength", 12.0f) && s.lateral_ca == 12.0f);
    CHECK(!nlg::core::set_setting(s, "lateralCa", 1.0f) && s.lateral_ca == 12.0f);
}

// --- Adjustments (docs/12 M5): groups from other films and baked values, against nlglab pack-bake --set/--group-from

static BakeOptions adjusted(const std::string& json) {
    BakeOptions o;
    std::string err;
    CHECK_MSG(parse_adjust(json, o, err), err);
    return o;
}

TEST(pack_bake_adjust_matches_lab) {
    compare_case("warm400_set", "warm400", "neutral", 5503.0,
                 adjusted(R"({"values": {"halation.radiusUm": 260, "halation.strength.red": 0.05,
                              "adjacency.amount.green": 0.3, "grain.animatePreview": false}})"));
    compare_case("warm400_mix", "warm400", "neutral", 5503.0,
                 adjusted(R"({"groups": {"grain": "bwneutral400", "sharpness": "bwneutral400"},
                              "values": {"grain.sizeFactor": 1.5}})"));
    compare_case("bwneutral400_recip_mix", "bwneutral400", "neutral", 5503.0,
                 adjusted(R"({"groups": {"reciprocity": "teal100"}, "values": {"reciprocity.amount": 1.5}})"));
    compare_case("bwneutral400_color_grain", "bwneutral400", "neutral", 5503.0,
                 adjusted(R"({"groups": {"grain": "warm400"}})"));
    compare_case("warm400_halo_cinema", "warm400", "cinema", 5503.0,
                 adjusted(R"({"groups": {"halation": "cinemanight400"}})"));
}

// Plan 5b, task 1: halation, adjacency effects and grain bake as non-selectable modules at the site film
// (bake_from_pack_<id>); their baked values equal those of the lab (pack_ref/<set>/manifest.json, block modules)
TEST(pack_bake_film_modules_match_lab) {
    struct Set {
        const char* name;
        const char* film;
        const char* output;
        const char* adjust;
    };
    const Set sets[] = {
        {"warm400_neutral", "warm400", "neutral", ""},
        {"warm400_set", "warm400", "neutral",
         R"({"values": {"halation.radiusUm": 260, "halation.strength.red": 0.05, "adjacency.amount.green": 0.3,
             "grain.animatePreview": false}})"},
        {"warm400_mix", "warm400", "neutral",
         R"({"groups": {"grain": "bwneutral400", "sharpness": "bwneutral400"}, "values": {"grain.sizeFactor": 1.5}})"},
        {"bwneutral400_color_grain", "bwneutral400", "neutral", R"({"groups": {"grain": "warm400"}})"},
        {"warm400_halo_cinema", "warm400", "cinema", R"({"groups": {"halation": "cinemanight400"}})"},
    };
    Pack pack;
    std::string err;
    if (!std::ifstream(std::string(kPackDir) + "/index.json")) {
        ::nlg::test::skip("pack is missing");
        return;
    }
    CHECK_MSG(pack.open(kPackDir, err), err);
    for (const Set& s : sets) {
        const std::string ref_dir = std::string(kRefDir) + "/" + s.name;
        PreviewTables dev, ref;
        if (!load_from_directory(ref_dir, ref, err)) {
            ::nlg::test::skip(std::string(s.name) + " (" + err + ")");
            continue;
        }
        CHECK_MSG(pack.bake(s.film, s.output, 5503.0, dev, err, adjusted(s.adjust)), err);
        int selected = 0;
        for (int k : {kModule_halation, kModule_adjacency, kModule_grain}) selected += dev.modules[size_t(k)].selected;
        std::printf("    %s: %d of 3 film modules selected\n", s.name, selected);
        CHECK_MSG(dev.modules[kModule_grain].selected, std::string(s.name) + ": grain is missing");
        compare_film_modules(s.name, dev, ref, 4e-3f);
    }
}

// Grain from a film of the other process (negative/reversal) keeps the own process and D-max per layer (02 §7, like lab
// pack_adjust._fit_grain_process); the donor's grain stays (masses change, clumps and clouds stay)
TEST(pack_grain_group_keeps_own_process) {
    if (!std::ifstream(std::string(kPackDir) + "/index.json")) {
        ::nlg::test::skip("pack is missing");
        return;
    }
    Pack pack;
    std::string err;
    CHECK_MSG(pack.open(kPackDir, err), err);
    for (const auto& [film, output, donor] : {std::array<const char*, 3>{"warm400", "neutral", "teal100"},
                                             std::array<const char*, 3>{"teal100", "lighttable", "warm400"}}) {
        PreviewTables own, mixed, other;
        CHECK_MSG(pack.bake(film, output, 5503.0, own, err), err);
        CHECK_MSG(pack.bake(film, output, 5503.0, mixed, err,
                            adjusted(std::string(R"({"groups": {"grain": ")") + donor + "\"}}")), err);
        CHECK_MSG(pack.bake(donor, std::string(donor) == "teal100" ? "lighttable" : "neutral", 5503.0, other, err), err);
        const auto& o = own.modules[kModule_grain].values;
        const auto& m = mixed.modules[kModule_grain].values;
        const auto& d = other.modules[kModule_grain].values;
        const std::string what = std::string(film) + " + grain " + donor;
        CHECK_MSG(o.size() == size_t(kBakedSize_grain) && m.size() == o.size() && d.size() == o.size(), what);
        if (m.size() != o.size() || d.size() != o.size()) continue;
        CHECK_MSG(m[kBaked_grain_reversal] == o[kBaked_grain_reversal] && d[kBaked_grain_reversal] != o[kBaked_grain_reversal],
                  what + ": process");
        for (int i = 0; i < 6; ++i)  // the films have the same split, so the own film's D-max per sub-layer
            CHECK_MSG(std::fabs(m[kBaked_grain_layer_dmax + i] - o[kBaked_grain_layer_dmax + i]) <= 1e-5f, what + ": dmax");
        CHECK_MSG(m[kBaked_grain_clump_um] == d[kBaked_grain_clump_um] && m[kBaked_grain_n] == d[kBaked_grain_n], what);
        CHECK_MSG(m[kBaked_grain_layer_mass] != d[kBaked_grain_layer_mass], what + ": mass");
    }
}

TEST(pack_adjust_rejects_unknown) {
    BakeOptions o;
    std::string err;
    CHECK(parse_adjust("", o, err) && !o.adjusted());
    CHECK(!parse_adjust("{\"values\": {\"grain.sizeFactor\": \"gross\"}}", o, err));
    // Non-finite numbers (strtod reads 1e999 as infinity) are rejected, since 02.12.2026 already by the JSON parser
    CHECK(!parse_adjust("{\"fNumber\": 1e999}", o, err) && !err.empty());
    CHECK(!parse_adjust("{\"multiEv\": [0, -inf]}", o, err) && !err.empty());
    CHECK(!parse_adjust("{\"multiTransform\": [1, 0, 0, 1, 0, 1e999]}", o, err) && !err.empty());
    if (!std::ifstream(std::string(kPackDir) + "/index.json")) SKIP(std::string(kPackDir) + "/index.json is missing");
    Pack pack;
    CHECK_MSG(pack.open(kPackDir, err), err);
    PreviewTables t;
    CHECK(!pack.bake("warm400", "neutral", 5503.0, t, err, adjusted(R"({"values": {"grain.rmsGranularity": 20}})")));
    CHECK(!pack.bake("warm400", "neutral", 5503.0, t, err, adjusted(R"({"groups": {"color": "bwneutral400"}})")));
    CHECK(!pack.bake("warm400", "neutral", 5503.0, t, err, adjusted(R"({"groups": {"grain": "gibtsnicht"}})")));
}

// Baked values and groups come from schema.json: all 13 baked values and the four groups work, live and lab values do not
TEST(pack_adjust_keys_from_schema) {
    if (!std::ifstream(std::string(kPackDir) + "/schema.json")) SKIP(std::string(kPackDir) + "/schema.json is missing");
    Pack pack;
    std::string err;
    CHECK_MSG(pack.open(kPackDir, err), err);
    PreviewTables t;
    for (const char* key : {"halation.radiusUm", "halation.strength.red", "halation.strength.green",
                            "halation.strength.blue", "adjacency.amount.red", "adjacency.amount.green",
                            "adjacency.amount.blue", "adjacency.radiusUm.red", "adjacency.radiusUm.green",
                            "adjacency.radiusUm.blue", "grain.sizeFactor", "grain.animatePreview", "reciprocity.amount"}) {
        BakeOptions o;
        o.values.emplace_back(key, 1.0);
        CHECK_MSG(pack.bake("warm400", "neutral", 5503.0, t, err, o), std::string(key) + ": " + err);
    }
    for (const char* key : {"develop.pushPull", "halation.amount", "grain.rmsGranularity"}) {
        BakeOptions o;
        o.values.emplace_back(key, 1.0);
        CHECK_MSG(!pack.bake("warm400", "neutral", 5503.0, t, err, o), key);
    }
    for (const char* group : {"halation", "sharpness", "grain", "reciprocity"}) {
        BakeOptions o;
        o.groups.emplace_back(group, "bwneutral400");
        CHECK_MSG(pack.bake("warm400", "neutral", 5503.0, t, err, o), std::string(group) + ": " + err);
    }
}

// schema.json format 2: plugins of a module refer with "module" to their parameters in "modules"; format 1 and a
// missing module are errors (read_schema, testable without signature)
TEST(pack_rejects_schema_v1) {
    using nlg::json::Value;
    auto parse = [](const char* text) {
        Value v;
        std::string e;
        nlg::json::parse(text, v, e);
        return v;
    };
    std::vector<std::string> keys;
    std::map<std::string, std::pair<double, double>> ranges;
    std::vector<SchemaGroup> groups;
    std::string err;
    const char* kV1 = R"({"formatVersion": 1, "mixable": ["halation"], "plugins": {"halation": {"id": "nlg.op.halation",
        "group": "halation", "params": [{"path": "radiusUm", "kind": "number", "device": "bake"}]}}})";
    CHECK(!read_schema(parse(kV1), keys, ranges, groups, err) && err.find("format 2") != std::string::npos);
    CHECK(!read_schema(parse("{}"), keys, ranges, groups, err) && err.find("format 2") != std::string::npos);
    const char* kV2 = R"({"formatVersion": 2, "mixable": ["halation", "reciprocity"],
        "groupFiles": {"halation": [], "reciprocity": ["recip"]},
        "modules": {"halation": {"plugin": "halation", "params": [
            {"name": "strength", "path": "amount", "kind": "number", "device": "live:halation:rel", "range": [0, 5]},
            {"name": "radius_um", "path": "radiusUm", "kind": "number", "device": "bake", "range": [10, 1000]},
            {"name": "strength_red", "path": "strength.red", "kind": "number", "device": "bake"},
            {"name": "estimate", "path": "estimate", "kind": "bool", "device": "lab"}]}},
        "plugins": {"halation": {"id": "nlg.op.halation", "group": "halation", "module": "halation"},
                    "reciprocity": {"id": "nlg.op.reciprocity", "group": "reciprocity", "params": [
                        {"path": "amount", "kind": "number", "device": "bake", "range": [0, 3]}]}}})";
    CHECK_MSG(read_schema(parse(kV2), keys, ranges, groups, err), err);
    CHECK((keys == std::vector<std::string>{"halation.radiusUm", "halation.strength.red", "reciprocity.amount"}));
    CHECK(ranges.size() == 2 && ranges.at("halation.radiusUm") == std::make_pair(10.0, 1000.0) &&
          ranges.at("reciprocity.amount") == std::make_pair(0.0, 3.0));
    CHECK(groups.size() == 2 && groups[0].name == "halation" && (groups[0].plugins == std::vector<std::string>{"halation"}) &&
          groups[0].files.empty() && (groups[1].files == std::vector<std::string>{"recip"}));
    const char* kMissing = R"({"formatVersion": 2, "plugins": {"halation": {"id": "nlg.op.halation",
        "group": "halation", "module": "halation"}}})";
    CHECK(!read_schema(parse(kMissing), keys, ranges, groups, err) && err.find("halation") != std::string::npos);
    // Module entry without params or with params that is not a list; plugin does not match the plugin that it refers to
    const char* kNoParams = R"({"formatVersion": 2, "modules": {"halation": {"plugin": "halation"}},
        "plugins": {"halation": {"id": "nlg.op.halation", "group": "halation", "module": "halation"}}})";
    CHECK(!read_schema(parse(kNoParams), keys, ranges, groups, err) && err.find("modules.halation.params") != std::string::npos);
    const char* kParamsObject = R"({"formatVersion": 2, "modules": {"halation": {"plugin": "halation", "params": {}}},
        "plugins": {"halation": {"id": "nlg.op.halation", "group": "halation", "module": "halation"}}})";
    CHECK(!read_schema(parse(kParamsObject), keys, ranges, groups, err) &&
          err.find("modules.halation.params") != std::string::npos);
    const char* kWrongPlugin = R"({"formatVersion": 2, "modules": {"halation": {"plugin": "grain", "params": []}},
        "plugins": {"halation": {"id": "nlg.op.halation", "group": "halation", "module": "halation"}}})";
    CHECK(!read_schema(parse(kWrongPlugin), keys, ranges, groups, err) &&
          err.find("modules.halation.plugin") != std::string::npos && err.find("grain") != std::string::npos);
    std::printf("    wrong plugin: %s\n", err.c_str());
}

// Format and grid: a pack with another formatVersion, another wavelength grid or a wrong table shape is
// rejected (the checks run in Pack::open or when loading each part)
TEST(pack_rejects_wrong_format_and_shapes) {
    using nlg::json::Value;
    auto parse = [](const char* text) {
        Value v;
        std::string e;
        nlg::json::parse(text, v, e);
        return v;
    };
    const Value index = parse(R"({"formatVersion": 1})"), basis = parse(R"({"wavelengths": [380, 780, 5]})");
    std::string err;
    CHECK_MSG(check_pack_format(index, basis, err), err);
    CHECK(!check_pack_format(parse(R"({"formatVersion": 2})"), basis, err) && err.find("formatVersion") != std::string::npos);
    CHECK(!check_pack_format(parse("{}"), basis, err));
    CHECK(!check_pack_format(index, parse(R"({"wavelengths": [380, 780, 10]})"), err) &&
          err.find("wavelength grid") != std::string::npos);
    CHECK(!check_pack_format(index, parse(R"({"wavelengths": [400, 700, 5]})"), err));
    CHECK(!check_pack_format(index, parse("{}"), err));
    CHECK_MSG(check_array_shape("cmfs", {81, 3}, err), err);
    CHECK_MSG(check_array_shape("a_reach", {3, 64, 64}, err), err);
    CHECK_MSG(check_array_shape("unbekannt", {7}, err), err);
    CHECK(!check_array_shape("cmfs", {3, 81}, err) && err.find("cmfs") != std::string::npos);
    std::printf("    wrong shape: %s\n", err.c_str());
    CHECK(!check_array_shape("d_curves", {3, 512}, err));
    CHECK(!check_array_shape("a_reach", {3, 64}, err));
    CHECK(!check_array_shape("recip", {3, 0}, err));
    // Sizes the shader samples with fixed texel centres (FILM-05): other sizes are rejected
    CHECK_MSG(check_array_shape("recip", {3, 512}, err), err);
    CHECK(!check_array_shape("recip", {3, 256}, err) && err.find("recip") != std::string::npos);
    CHECK(!check_array_shape("a_reach", {3, 96, 96}, err) && err.find("a_reach") != std::string::npos);
}

// Signed packs (docs/01 §9): loadable unchanged, rejected if modified or without signature
TEST(pack_signature_is_enforced) {
    namespace fs = std::filesystem;
    if (!std::ifstream(std::string(kPackDir) + "/signature.json")) {
        ::nlg::test::skip("pack without signature");
        return;
    }
    const fs::path src = kPackDir, dst = "/data/local/tmp/nlg_pack_tamper";
    std::error_code ec;
    fs::remove_all(dst, ec);
    fs::create_directories(dst, ec);
    for (const char* rel : {"index.json", "pairs.json", "schema.json", "creative.json", "signature.json"})
        fs::copy_file(src / rel, dst / rel, fs::copy_options::overwrite_existing, ec);
    for (const char* dir : {"basis", "films/warm400", "outputs/neutral"}) {
        fs::create_directories(dst / dir, ec);
        fs::copy(src / dir, dst / dir, fs::copy_options::recursive | fs::copy_options::overwrite_existing, ec);
    }
    Pack pack;
    std::string err;
    PreviewTables t;
    CHECK_MSG(pack.open(dst.string(), err), err);
    CHECK_MSG(pack.bake("warm400", "neutral", 5503.0, t, err), err);  // subset as in the app: works
    // Path traversal in the film id: the path is not in the signed list
    CHECK(!pack.bake("../films/warm400", "neutral", 5503.0, t, err) && err.find("is not signed") != std::string::npos);
    std::printf("    path traversal: %s\n", err.c_str());
    CHECK(!pack.bake("warm400", "neutral", 0.0, t, err));  // color temperature must be positive
    CHECK(!pack.bake("warm400", "neutral", std::nan(""), t, err));
    {  // modify one byte in the film
        std::fstream f(dst / "films/warm400/film.json", std::ios::in | std::ios::out | std::ios::binary);
        f.seekp(10);
        f.put('X');
    }
    Pack p2;
    CHECK(p2.open(dst.string(), err));
    CHECK(!p2.bake("warm400", "neutral", 5503.0, t, err) && err.find("modified") != std::string::npos);
    std::printf("    modified: %s\n", err.c_str());
    {  // change one file hash inside the payload, keep the old signature
        std::string text;
        {
            std::ifstream in(dst / "signature.json", std::ios::binary);
            text.assign(std::istreambuf_iterator<char>(in), std::istreambuf_iterator<char>());
        }
        nlg::json::Value sig, payload;
        CHECK_MSG(nlg::json::parse(text, sig, err) && nlg::json::parse(sig["payload"].str(), payload, err), err);
        const std::string hash = payload["files"].object.empty() ? "" : payload["files"].object.front().second.str();
        const size_t at = hash.empty() ? std::string::npos : text.find(hash);
        CHECK(at != std::string::npos);
        if (at != std::string::npos) {
            text[at] = text[at] == '0' ? '1' : '0';
            std::ofstream(dst / "signature.json", std::ios::binary | std::ios::trunc) << text;
            Pack p4;
            CHECK(!p4.open(dst.string(), err) && err.find("Pack signature invalid") != std::string::npos);
            std::printf("    payload modified: %s\n", err.c_str());
        }
    }
    fs::remove(dst / "signature.json", ec);
    Pack p3;
    CHECK(!p3.open(dst.string(), err));
    std::printf("    without signature: %s\n", err.c_str());
    fs::remove_all(dst, ec);
}

// --- Creative blocks in the viewfinder (docs/13 §7), against nlglab pack-bake --modules ---------------------------

// Blocks with numeric values; other kinds (text, list) via parse_adjust
static BakeOptions with_modules(std::vector<std::string> modules, std::vector<std::pair<std::string, double>> values = {}) {
    BakeOptions o;
    o.modules = std::move(modules);
    for (const auto& [key, v] : values) {
        nlg::json::Value n;
        n.type = nlg::json::Value::Type::Number;
        n.number = v;
        o.module_values.emplace_back(key, n);
    }
    return o;
}

static void compare_modules(const std::string& name, const std::string& film, const std::string& output, double cct,
                            const BakeOptions& options) {
    compare_case(name, film, output, cct, options);
    const std::string ref_dir = std::string(kRefDir) + "/" + name;
    if (!std::ifstream(ref_dir + "/manifest.json")) SKIP(ref_dir + "/manifest.json is missing");
    Pack pack;
    std::string err;
    CHECK_MSG(pack.open(kPackDir, err), err);
    PreviewTables dev, ref;
    CHECK_MSG(pack.bake(film, output, cct, dev, err, options), err);
    CHECK_MSG(load_from_directory(ref_dir, ref, err), err);
    auto near = [](float a, float b) { return std::fabs(a - b) <= 1e-4f * std::max(1.0f, std::fabs(b)); };
    CHECK_MSG(dev.scene_ops.size() == ref.scene_ops.size(), name + ": Bausteine");
    // Modules with bake (graduated filter, light leak, multiple exposure, dodge and burn, Sabattier …): selection and baked values
    // (bake.out) as in the lab, relative 2e-4 (as formerly sab_h2): H₂ and flash are small (~0.005 … 0.06), an absolute
    // limit would let percentage errors through there
    auto near_rel = [](float a, float b) { return std::fabs(a - b) <= 2e-4f * std::max(1e-3f, std::fabs(b)); };
    float worst = 0.0f;
    for (int k = 0; k < kModuleCount; ++k) {
        const ModuleBaked &a = dev.modules[size_t(k)], &b = ref.modules[size_t(k)];
        const std::string mod = name + ": module " + std::to_string(k);
        CHECK_MSG(a.selected == b.selected && a.values.size() == b.values.size(), mod + " selected");
        for (size_t i = 0; i < a.values.size() && i < b.values.size(); ++i) {
            CHECK_MSG(near_rel(a.values[i], b.values[i]), mod + " Backwert " + std::to_string(i) + ": " +
                                                              std::to_string(a.values[i]) + " instead of " +
                                                              std::to_string(b.values[i]));
            worst = std::max(worst, std::fabs(a.values[i] - b.values[i]) / std::max(1e-3f, std::fabs(b.values[i])));
        }
    }
    std::printf("    %s: baked values max. relative deviation %.2e\n", name.c_str(), double(worst));
    for (size_t i = 0; i < dev.scene_ops.size() && i < ref.scene_ops.size(); ++i) {
        const auto &a = dev.scene_ops[i], &b = ref.scene_ops[i];
        CHECK_MSG(a.op == b.op && near(a.amount, b.amount) && a.radii_um.size() == b.radii_um.size(), name + ": Leuchten");
        for (size_t k = 0; k < a.radii_um.size() && k < b.radii_um.size(); ++k)
            CHECK_MSG(near(a.radii_um[k], b.radii_um[k]) && near(a.weights[k], b.weights[k]), name + ": light source kernel");
    }
}

TEST(pack_bake_graduated_matches_lab) {
    compare_modules("warm400_verlauf", "warm400", "neutral", 5503.0, with_modules({"verlauf2-weich"}));
    compare_modules("warm400_verlauf_tabak", "warm400", "neutral", 5503.0,
                    with_modules({"verlauf-tabak"}, {{"graduated.angleDeg", 30.0}}));
    compare_modules("warm400_verlauf_umgekehrt", "warm400", "neutral", 5503.0, with_modules({"verlauf-umgekehrt"}));
}

TEST(pack_bake_scene_optics_matches_lab) {
    compare_modules("warm400_aura", "warm400", "neutral", 5503.0, with_modules({"aura135"}));
    compare_modules("warm400_flou", "warm400", "neutral", 5503.0, with_modules({"flou1-4"}));
    compare_modules("cinemanight400_patina", "cinemanight400", "cinema", 3200.0, with_modules({"patina35"}));
}

// Size 0 (ranges from module.yaml are checked in Kotlin only) gives an empty mask instead of 0/0 = NaN
TEST(light_leak_zero_size_is_finite) {
    for (const char* kind : {"front", "leader", "edge"})
        for (double size : {0.0, -1.0}) {
            const auto m = creative::light_leak(8, 12, 3000.0, kind, "left", size, 7);
            CHECK(m.size() == 96u);
            for (double v : m) CHECK(v == 0.0);
        }
}

TEST(pack_bake_light_leak_matches_lab) {
    compare_modules("warm400_rueckwand", "warm400", "neutral", 5503.0, with_modules({"rueckwand"}));
    compare_modules("cinemanight400_rueckwand", "cinemanight400", "cinema", 3200.0, with_modules({"rueckwand"}));
    compare_modules("teal100_filmanfang", "teal100", "lighttable", 5503.0, with_modules({"filmanfang"}));
    compare_modules("warm400_balgen", "warm400", "neutral", 5503.0, with_modules({"balgen"}, {{"light-leak.seed", 7.0}}));
}

TEST(pack_bake_darkroom_matches_lab) {
    compare_modules("warm400_rand", "warm400", "neutral", 5503.0, with_modules({"rand-nachbelichten"}));
    compare_modules("cinemanight400_rand", "cinemanight400", "cinema", 3200.0, with_modules({"rand-nachbelichten"}));
    compare_modules("bwneutral400_himmel", "bwneutral400", "baryta-glossy", 5503.0, with_modules({"himmel-nachbelichten"}));
    compare_modules("bwneutral400_selen", "bwneutral400", "baryta-glossy", 5503.0, with_modules({"selen"}));
    compare_modules("bwneutral400_sepia_teil", "bwneutral400", "baryta-glossy", 5503.0, with_modules({"sepia-teil"}));
    compare_modules("bwneutral400_eisenblau", "bwneutral400", "baryta-glossy", 5503.0, with_modules({"eisenblau"}));
    compare_modules("warm400_sabattier", "warm400", "neutral", 5503.0,
                    with_modules({"sabattier-film"}, {{"second-exposure.mackie", 0.0}}));
    compare_modules("bwneutral400_sabattier_papier", "bwneutral400", "baryta-glossy", 5503.0,
                    with_modules({"sabattier-papier"}, {{"second-exposure-paper.mackie", 0.0}}));
    compare_modules("warm400_sabattier_mackie", "warm400", "neutral", 5503.0, with_modules({"sabattier-film"}));
    compare_modules("bwneutral400_sabattier_papier_mackie", "bwneutral400", "baryta-glossy", 5503.0,
                    with_modules({"sabattier-papier"}));
}

TEST(pack_bake_multi_exposure_matches_lab) {
    compare_modules("warm400_doppel", "warm400", "neutral", 5503.0, with_modules({"doppel"}));
    compare_modules("cinemanight400_dreifach", "cinemanight400", "cinema", 3200.0,
                    with_modules({"dreifach"}, {{"multi-exposure.intermittency", 0.2}}));
}

TEST(pack_modules_listed_and_checked) {
    if (!std::ifstream(std::string(kPackDir) + "/index.json")) SKIP(std::string(kPackDir) + "/index.json is missing");
    Pack pack;
    std::string err;
    CHECK_MSG(pack.open(kPackDir, err), err);
    PreviewTables t;
    CHECK(!pack.bake("warm400", "neutral", 5503.0, t, err, with_modules({"selen"})));  // toning only on B&W paper
    CHECK(!pack.bake("warm400", "neutral", 5503.0, t, err, with_modules({"verlauf2-weich"}, {{"graduated.gibtsnicht", 1}})));
    CHECK(!pack.bake("warm400", "neutral", 5503.0, t, err, with_modules({"gibtsnicht"})));
    // creative.json: every block names its module (field module, spec §5.4); it must match the plugin, a wrong
    // or missing field is an error
    std::string text;
    CHECK(read_file(std::string(kPackDir) + "/creative.json", text));
    nlg::json::Value creative;
    CHECK_MSG(nlg::json::parse(text, creative, err), err);
    const ModuleBakeTable table = generated_bake_table();
    for (const auto& e : creative["modules"].array) {
        const ModuleBakeInfo* info = table.by_plugin(e["plugin"].str());
        CHECK_MSG(info && e["module"].str() == info->id, e["id"].str());
    }
    std::vector<ModuleSelection> sel;
    CHECK_MSG(resolve_selection(creative, with_modules({"selen"}), sel, err), err);
    auto selen_entry = [&]() -> nlg::json::Value& {
        for (auto& [key, list] : creative.object)
            if (key == "modules")
                for (auto& e : list.array)
                    if (e["id"].str() == "selen") return e;
        static nlg::json::Value none;
        CHECK(false);
        return none;
    };
    for (auto& [key, v] : selen_entry().object)
        if (key == "module") v.string = "dodge";
    CHECK(!resolve_selection(creative, with_modules({"selen"}), sel, err));
    CHECK_MSG(err == "Block selen: module dodge does not match plugin toning", err);
    auto& fields = selen_entry().object;
    std::erase_if(fields, [](const auto& f) { return f.first == "module"; });
    CHECK(!resolve_selection(creative, with_modules({"selen"}), sel, err));
    CHECK_MSG(err == "Block selen: field module is missing", err);
}

// Foreign recipes: baked values outside the schema range are clamped, block values limited (no
// giant loop, no radii with tens of thousands of samples per pixel)
TEST(pack_adjust_values_clamped_to_schema) {
    if (!std::ifstream(std::string(kPackDir) + "/schema.json")) SKIP(std::string(kPackDir) + "/schema.json is missing");
    Pack pack;
    std::string err;
    CHECK_MSG(pack.open(kPackDir, err), err);
    PreviewTables t;
    CHECK_MSG(pack.bake("warm400", "neutral", 5503.0, t, err,
                        adjusted(R"({"values": {"halation.radiusUm": 1e6, "adjacency.radiusUm.red": -5,
                                     "adjacency.radiusUm.green": 1e9}})")), err);
    CHECK(t.modules[kModule_halation].values[kBaked_halation_radius_um] == 1000.0f);  // schema.json: 10 … 1000 µm
    const auto& adj = t.modules[kModule_adjacency].values;
    CHECK(adj[kBaked_adjacency_radius_um] == 1.0f && adj[kBaked_adjacency_radius_um + 1] == 200.0f);  // 1 … 200 µm
    CHECK_MSG(pack.bake("warm400", "neutral", 5503.0, t, err,
                        with_modules({"flou1-4"}, {{"diffusion.levels", 1e9}, {"diffusion.radiusUm", 1e6}})), err);
    bool found = false;
    for (const auto& op : t.scene_ops)
        if (op.op == "diffusion") {
            found = true;
            CHECK(op.radii_um.size() == 7);  // levels clamped to the module.yaml range 2 … 7
            for (float r : op.radii_um) CHECK(r <= 10000.0f);
        }
    CHECK(found);
    CHECK_MSG(pack.bake("warm400", "neutral", 5503.0, t, err,
                        with_modules({"flou1-4"}, {{"diffusion.radiusUm", 0.0}})), err);
    for (const auto& op : t.scene_ops)
        if (op.op == "diffusion") {
            float wsum = 0.0f;
            for (float r : op.radii_um) CHECK(r >= 1.0f);
            for (float w : op.weights) {
                CHECK(std::isfinite(w));
                wsum += w;
            }
            CHECK(std::fabs(wsum - 1.0f) < 1e-4f);
        }
    // tail clamped to the module.yaml range 2.05 … 4 (before: invalid weights)
    CHECK_MSG(pack.bake("warm400", "neutral", 5503.0, t, err, with_modules({"flou1-4"}, {{"diffusion.tail", 1e6}})), err);
    // light_leak strengthEv = 2000 gave inf · 0 = NaN texels; clamped to 0 … 14 EV
    CHECK_MSG(pack.bake("teal100", "lighttable", 5503.0, t, err,
                        with_modules({"filmanfang"}, {{"light-leak.strengthEv", 2000.0}})), err);
    for (const auto& [tname, table] : t.tables)
        for (uint16_t h : table.data) CHECK_MSG(std::isfinite(half_to_float(h)), "table " + tname);
    CHECK_MSG(pack.bake("warm400", "neutral", 5503.0, t, err, with_modules({"patina35"}, {{"veil.radiusUm", 1e7}})), err);
    for (const auto& op : t.scene_ops)
        if (op.op == "veil") CHECK(op.radii_um.size() == 1 && op.radii_um[0] == 10000.0f);
}

// Block values at the edge of the Kotlin range (EV −20 … 20, PresetShare): all tables and values stay finite
TEST(pack_module_ev_extremes_finite) {
    if (!std::ifstream(std::string(kPackDir) + "/index.json")) SKIP(std::string(kPackDir) + "/index.json is missing");
    Pack pack;
    std::string err;
    CHECK_MSG(pack.open(kPackDir, err), err);
    struct Case {
        const char *film, *output, *module, *key;
    };
    const Case cases[] = {{"warm400", "neutral", "sabattier-film", "second-exposure.strengthEv"},
                          {"warm400", "neutral", "doppel", "multi-exposure.evEach"},
                          {"teal100", "lighttable", "filmanfang", "light-leak.strengthEv"}};
    for (const Case& c : cases)
        for (double ev : {-20.0, 20.0}) {
            const std::string name = std::string(c.module) + " " + c.key + "=" + std::to_string(ev);
            PreviewTables t;
            CHECK_MSG(pack.bake(c.film, c.output, 5503.0, t, err, with_modules({c.module}, {{c.key, ev}})),
                      name + ": " + err);
            for (const auto& [tname, table] : t.tables) {
                size_t bad = 0;
                for (uint16_t h : table.data) bad += !std::isfinite(half_to_float(h));
                CHECK_MSG(bad == 0, name + ": table " + tname + " with " + std::to_string(bad) + " non-finite values");
            }
            bool ok = true;
            for (const ModuleBaked& b : t.modules)  // among others p, q and H₂ of the Sabattier (sabattier_film)
                for (float v : b.values) ok = ok && std::isfinite(v);
            for (float v : t.amount_max) ok = ok && std::isfinite(v);
            CHECK_MSG(ok, name + ": values");
        }
}

// Light source blocks append their steps to scene_ops in recipe order (scope cut 5, Plan 3): two or three
// blocks in different orders, each entry bit-identical to that of the block alone
TEST(pack_scene_ops_in_recipe_order) {
    if (!std::ifstream(std::string(kPackDir) + "/index.json")) SKIP(std::string(kPackDir) + "/index.json is missing");
    Pack pack;
    std::string err;
    CHECK_MSG(pack.open(kPackDir, err), err);
    auto same = [](const PreviewTables::SceneOp& a, const PreviewTables::SceneOp& b) {
        return a.op == b.op && std::memcmp(&a.amount, &b.amount, sizeof(float)) == 0 && a.radii_um == b.radii_um &&
               a.weights == b.weights;
    };
    PreviewTables glow, veil, diff;
    CHECK_MSG(pack.bake("warm400", "neutral", 5503.0, glow, err, with_modules({"aura135"})), err);
    CHECK_MSG(pack.bake("warm400", "neutral", 5503.0, veil, err, with_modules({"patina35"})), err);
    CHECK_MSG(pack.bake("warm400", "neutral", 5503.0, diff, err, with_modules({"flou1-4"})), err);
    CHECK(glow.scene_ops.size() == 1 && veil.scene_ops.size() == 1 && diff.scene_ops.size() == 1);
    if (glow.scene_ops.size() != 1 || veil.scene_ops.size() != 1 || diff.scene_ops.size() != 1) return;
    CHECK(!same(glow.scene_ops[0], veil.scene_ops[0]) && !same(glow.scene_ops[0], diff.scene_ops[0]));
    const PreviewTables::SceneOp *g = &glow.scene_ops[0], *v = &veil.scene_ops[0], *d = &diff.scene_ops[0];
    struct Case {
        std::vector<std::string> modules;
        std::vector<const PreviewTables::SceneOp*> want;
    };
    const Case cases[] = {{{"aura135", "patina35"}, {g, v}},
                          {{"patina35", "aura135"}, {v, g}},
                          {{"flou1-4", "aura135", "patina35"}, {d, g, v}},
                          {{"patina35", "flou1-4", "aura135"}, {v, d, g}},
                          {{"aura135", "aura135"}, {g, g}}};  // the same variant twice: two entries
    for (const Case& c : cases) {
        std::string name;
        for (const auto& m : c.modules) name += m + " ";
        PreviewTables t;
        CHECK_MSG(pack.bake("warm400", "neutral", 5503.0, t, err, with_modules(c.modules)), err);
        CHECK_MSG(t.scene_ops.size() == c.want.size(), name + ": number of light sources");
        for (size_t i = 0; i < c.want.size() && i < t.scene_ops.size(); ++i)
            CHECK_MSG(same(t.scene_ops[i], *c.want[i]), name + ": Leuchte " + std::to_string(i));
    }
}

// --- Dispatchers of the modules (module_bake.h, Plan 3 task 3) ------------------------------------------------------
// The tests check the rules of the selection with their own bake table (without the light sources, without bake functions except
// for the graduated filter). pack_module_selection_generated_table and the tests after it check the generated table.

namespace {

constexpr BakeOutInfo kTestGradOut[] = {{"angle_deg", 0, 1}, {"offset_mm", 1, 1}, {"rgb", 2, 3}};
const char* const kTestLeakWrites[] = {"leak"};

bool test_bake_graduated(const BakeContext&, const nlg::json::Value& v, ModuleBakeOut& out, std::string&) {
    out.set("angle_deg", static_cast<float>(v["angleDeg"].num()));
    return true;
}

// Default values (ModuleBakeInfo::defaults) only for the graduated filter, with own values instead of the generated
const ModuleBakeInfo kTestBakes[] = {
    {kModule_graduated, "graduated", "graduated", BakeSite::Exposure, nullptr, kTestGradOut, 3, nullptr, 0,
     &test_bake_graduated, R"({"angleDeg": 5.0, "reverse": false})"},
    {kModule_light_leak, "light_leak", "light-leak", BakeSite::Exposure, nullptr, nullptr, 0, kTestLeakWrites, 1, nullptr,
     nullptr},
    {kModule_sabattier_film, "sabattier_film", "second-exposure", BakeSite::Film, "sabattier", nullptr, 0, nullptr, 0,
     nullptr, nullptr},
    {kModule_dodge, "dodge", "dodge-burn", BakeSite::Output, nullptr, nullptr, 0, nullptr, 0, nullptr, nullptr},
    {kModule_sabattier_paper, "sabattier_paper", "second-exposure-paper", BakeSite::Output, "sabattier", nullptr, 0,
     nullptr, 0, nullptr, nullptr},
    {kModule_toning, "toning", "toning", BakeSite::Output, nullptr, nullptr, 0, nullptr, 0, nullptr, nullptr},
};
const ModuleBakeTable kTestTable{kTestBakes, static_cast<int>(sizeof(kTestBakes) / sizeof(kTestBakes[0]))};

bool load_creative(nlg::json::Value& creative) {
    std::string text, err;
    if (!read_file(std::string(kPackDir) + "/creative.json", text)) return false;
    CHECK_MSG(nlg::json::parse(text, creative, err), err);
    return true;
}

// Resolve the selection and bake at all three bake sites (with the test table)
std::vector<ModuleSelection> select_and_bake(const nlg::json::Value& creative, std::vector<std::string> modules,
                                             PreviewTables& t) {
    std::vector<ModuleSelection> sel;
    std::string err;
    CHECK_MSG(resolve_selection(creative, with_modules(std::move(modules)), sel, err, kTestTable), err);
    const nlg::json::Value none;
    const std::string kind = "scan";
    const std::vector<double> w;
    const BakeContext ctx{none, nullptr, nullptr, kind, 1440, 1080, 25.0f, 1.0, 1.0, 0.0, 1.0 / 125, w, {}, {}, {}, {},
                          {}, t};
    for (BakeSite site : {BakeSite::Exposure, BakeSite::Film, BakeSite::Output})
        CHECK_MSG(bake_modules(site, ctx, sel, t, err, kTestTable), err);
    return sel;
}

// Selected blocks; the non-selectable film modules (halation, adjacency effects, grain) bake on every bake since Plan 5b
// and do not count here
std::vector<int> selected_modules(const PreviewTables& t) {
    std::vector<int> r;
    for (int k = 0; k < kModuleCount; ++k)
        if (t.modules[size_t(k)].selected && k != kModule_halation && k != kModule_adjacency && k != kModule_grain)
            r.push_back(k);
    return r;
}

}  // namespace

TEST(pack_module_selection_resolves_plugins) {
    nlg::json::Value creative;
    if (!load_creative(creative)) return;
    PreviewTables t;
    const auto sel = select_and_bake(creative, {"verlauf2-weich"}, t);
    CHECK(sel.size() == 1 && sel[0].module == kModule_graduated);
    CHECK((selected_modules(t) == std::vector<int>{kModule_graduated}));
    const auto& g = t.modules[kModule_graduated];
    CHECK(g.values.size() == 5);  // size from bake.out
    CHECK(!g.values.empty() && g.values[0] == static_cast<float>(sel[0].values["angleDeg"].num()) && g.values[1] == 0.0f);
    std::vector<ModuleSelection> none;
    std::string err;
    // Errors as before: block is missing, value unknown; switches stay switches
    CHECK(!resolve_selection(creative, with_modules({"gibtsnicht"}), none, err, kTestTable));
    CHECK(err == "Creative block gibtsnicht not in pack");
    CHECK(!resolve_selection(creative, with_modules({"verlauf2-weich"}, {{"graduated.gibtsnicht", 1.0}}), none, err,
                             kTestTable));
    CHECK(err == "graduated.gibtsnicht: unknown value");
    // A plugin without a module with bake (glow is missing in kTestTable) matches no module
    CHECK(!resolve_selection(creative, with_modules({"verlauf2-weich", "aura135"}), none, err, kTestTable));
    CHECK_MSG(err == "Block aura135: module glow does not match plugin glow", err);
    CHECK_MSG(resolve_selection(creative, with_modules({"verlauf2-weich"}, {{"graduated.reverse", 1.0},
                                                                           {"graduated.angleDeg", 30.0}}),
                                none, err, kTestTable),
              err);
    CHECK(none.size() == 1 && none[0].values["reverse"].type == nlg::json::Value::Type::Bool &&
          none[0].values["reverse"].flag() && none[0].values["angleDeg"].num() == 30.0);
}

// exclusive (scope cut 4): Sabattier on film and paper → paper (later bake site), in both orders
TEST(pack_module_selection_exclusive) {
    nlg::json::Value creative;
    if (!load_creative(creative)) return;
    for (const auto& mods : {std::vector<std::string>{"sabattier-film", "sabattier-papier"},
                             std::vector<std::string>{"sabattier-papier", "sabattier-film"}}) {
        PreviewTables t;
        const auto sel = select_and_bake(creative, mods, t);
        CHECK_MSG(sel.size() == 1 && sel[0].module == kModule_sabattier_paper, mods[0]);
        CHECK_MSG((selected_modules(t) == std::vector<int>{kModule_sabattier_paper}), mods[0]);
    }
    PreviewTables t;  // alone the film Sabattier stays selected
    select_and_bake(creative, {"sabattier-film"}, t);
    CHECK((selected_modules(t) == std::vector<int>{kModule_sabattier_film}));
}

// Scope cut 5: two variants of a module at film/output → the first wins; at exposure every entry
TEST(pack_module_selection_duplicate_first_wins) {
    nlg::json::Value creative;
    if (!load_creative(creative)) return;
    struct Case {
        std::vector<std::string> modules;
        int module;
        const char *key, *want;
    };
    const Case cases[] = {{{"selen", "sepia"}, kModule_toning, "toner", "selen"},
                          {{"sepia", "selen"}, kModule_toning, "toner", "sepia"},
                          {{"rand-nachbelichten", "himmel-nachbelichten"}, kModule_dodge, "edges", "all"},
                          {{"himmel-nachbelichten", "rand-nachbelichten"}, kModule_dodge, "edges", "top"}};
    for (const Case& c : cases) {
        PreviewTables t;
        const auto sel = select_and_bake(creative, c.modules, t);
        CHECK_MSG(sel.size() == 1 && sel[0].module == c.module && sel[0].values[c.key].str() == c.want, c.modules[0]);
    }
    PreviewTables t;
    const auto sel = select_and_bake(creative, {"verlauf2-weich", "verlauf3-hart"}, t);
    CHECK(sel.size() == 2 && sel[0].values["hardness"].str() == "weich" && sel[1].values["hardness"].str() == "hart");
    // The last variant at exposure overwrites the baked values (as before in Pack::bake)
    CHECK(t.modules[kModule_graduated].values[0] == static_cast<float>(sel[1].values["angleDeg"].num()));
}

// ModuleBakeOut writes only tables from bake.writes and values from bake.out
// Generated bake table (from task 5): graduated filter and light leak are selected by resolve_selection via plugin, Pack::bake bakes
// them at the site exposure. Without blocks nothing is selected. Two graduated filters in the recipe: the last replaces all
// baked values and the table of the earlier one (bake_from_pack_graduated always sets all values).
TEST(pack_module_selection_generated_table) {
    nlg::json::Value creative;
    if (!load_creative(creative)) return;
    std::vector<ModuleSelection> sel;
    std::string err;
    CHECK_MSG(resolve_selection(creative, with_modules({"verlauf2-weich", "aura135", "rueckwand"}), sel, err), err);
    CHECK(sel.size() == 3 && sel[0].module == kModule_graduated && sel[1].module == kModule_glow &&
          sel[2].module == kModule_light_leak);
    Pack pack;
    CHECK_MSG(pack.open(kPackDir, err), err);
    PreviewTables plain, both, hard, two;
    CHECK_MSG(pack.bake("warm400", "neutral", 5503.0, plain, err), err);
    CHECK(selected_modules(plain).empty() && !plain.table("a_lut_grad") && !plain.table("leak"));
    // without blocks: only the film data of warm400 (Plan 5b)
    CHECK(plain.modules[kModule_halation].selected && plain.modules[kModule_adjacency].selected &&
          plain.modules[kModule_grain].selected);
    CHECK_MSG(pack.bake("warm400", "neutral", 5503.0, both, err, with_modules({"verlauf2-weich", "rueckwand"})), err);
    CHECK((selected_modules(both) == std::vector<int>{kModule_graduated, kModule_light_leak}));
    CHECK(both.table("a_lut_grad") && both.table("leak"));
    const auto& g = both.modules[kModule_graduated].values;
    CHECK(g.size() == size_t(kBakedSize_graduated) && g[kBaked_graduated_soft] == 1.0f &&
          g[kBaked_graduated_reverse] == 0.0f && g[kBaked_graduated_width_mm] > 0.0f);
    CHECK(both.modules[kModule_light_leak].values.empty());  // bake.out empty
    CHECK_MSG(pack.bake("warm400", "neutral", 5503.0, hard, err, with_modules({"verlauf3-hart"})), err);
    CHECK_MSG(pack.bake("warm400", "neutral", 5503.0, two, err, with_modules({"verlauf2-weich", "verlauf3-hart"})), err);
    CHECK(two.modules[kModule_graduated].values == hard.modules[kModule_graduated].values);
    CHECK(two.modules[kModule_graduated].values != g);
    CHECK(two.table("a_lut_grad") && hard.table("a_lut_grad") &&
          two.table("a_lut_grad")->data == hard.table("a_lut_grad")->data);
}

// From task 6: multiple exposure (exposure) and dodge and burn (output) via the generated table. Two multiple exposures:
// the last one acts (all baked values replaced); two dodge blocks: the first one acts, in both orders
TEST(pack_module_selection_multi_and_dodge) {
    Pack pack;
    std::string err;
    CHECK_MSG(pack.open(kPackDir, err), err);
    auto bake = [&](std::vector<std::string> mods) {
        PreviewTables t;
        CHECK_MSG(pack.bake("warm400", "neutral", 5503.0, t, err, with_modules(std::move(mods))), err);
        return t;
    };
    const PreviewTables dopp = bake({"doppel"}), drei = bake({"dreifach"}), both = bake({"doppel", "dreifach"});
    const auto& d = dopp.modules[kModule_multi_exposure];
    CHECK(d.selected && d.values.size() == size_t(kBakedSize_multi_exposure));
    CHECK(d.values.size() == 3 && d.values[kBaked_multi_exposure_ev_each] == -1.0f &&
          d.values[kBaked_multi_exposure_shutter_s] == 0.0f);  // shutterS zero = 0 = like the first
    CHECK(both.modules[kModule_multi_exposure].values == drei.modules[kModule_multi_exposure].values);
    CHECK(both.modules[kModule_multi_exposure].values != d.values);
    const PreviewTables rand = bake({"rand-nachbelichten"}), himmel = bake({"himmel-nachbelichten"});
    const PreviewTables rh = bake({"rand-nachbelichten", "himmel-nachbelichten"});
    const PreviewTables hr = bake({"himmel-nachbelichten", "rand-nachbelichten"});
    CHECK(rand.modules[kModule_dodge].selected && rand.modules[kModule_dodge].values.empty());
    CHECK(rand.table("print_ev") && himmel.table("print_ev") && rh.table("print_ev") && hr.table("print_ev"));
    if (rand.table("print_ev") && himmel.table("print_ev") && rh.table("print_ev") && hr.table("print_ev")) {
        CHECK(rh.table("print_ev")->data == rand.table("print_ev")->data);
        CHECK(hr.table("print_ev")->data == himmel.table("print_ev")->data);
        CHECK(rand.table("print_ev")->data != himmel.table("print_ev")->data);
    }
    const PreviewTables plain = bake({});
    CHECK(!plain.modules[kModule_multi_exposure].selected && !plain.modules[kModule_dodge].selected &&
          !plain.table("print_ev"));
}

// From task 7: Sabattier on film (film) and paper (output) via the generated table. Both selected: only the
// paper Sabattier acts, with the same baked values as alone, in both orders (exclusive, scope cut 4; formerly
// it overwrote the fields of the film Sabattier). Without B&W paper an error with the previous message.
TEST(pack_module_selection_sabattier) {
    Pack pack;
    std::string err;
    CHECK_MSG(pack.open(kPackDir, err), err);
    auto bake = [&](const char* film, const char* output, std::vector<std::string> mods) {
        PreviewTables t;
        CHECK_MSG(pack.bake(film, output, 5503.0, t, err, with_modules(std::move(mods))), err);
        return t;
    };
    const PreviewTables film = bake("warm400", "neutral", {"sabattier-film"});
    const auto& f = film.modules[kModule_sabattier_film];
    CHECK(f.selected && !film.modules[kModule_sabattier_paper].selected);
    CHECK(f.values.size() == size_t(kBakedSize_sabattier_film));
    if (f.values.size() == size_t(kBakedSize_sabattier_film)) {
        CHECK(f.values[kBaked_sabattier_film_p] > 0.0f && f.values[kBaked_sabattier_film_q] > 0.0f);
        for (int k = 0; k < 3; ++k) CHECK(f.values[size_t(kBaked_sabattier_film_h2 + k)] > 0.0f);
        CHECK(f.values[kBaked_sabattier_film_mackie_um] == 70.0f);
    }
    const PreviewTables paper = bake("bwneutral400", "baryta-glossy", {"sabattier-papier"});
    const auto& p = paper.modules[kModule_sabattier_paper];
    CHECK(p.selected && !paper.modules[kModule_sabattier_film].selected);
    CHECK(p.values.size() == size_t(kBakedSize_sabattier_paper));
    if (p.values.size() == size_t(kBakedSize_sabattier_paper)) {
        for (int k = 0; k < 4; ++k) CHECK(p.values[size_t(kBaked_sabattier_paper_flash + k)] > 0.0f);
        // Times = paper times · autoScale of the pair
        CHECK(p.values[kBaked_sabattier_paper_t] > 0.0f && p.values[kBaked_sabattier_paper_t + 1] > 0.0f);
    }
    for (const auto& mods : {std::vector<std::string>{"sabattier-film", "sabattier-papier"},
                             std::vector<std::string>{"sabattier-papier", "sabattier-film"}}) {
        const PreviewTables both = bake("bwneutral400", "baryta-glossy", mods);
        CHECK_MSG(!both.modules[kModule_sabattier_film].selected && both.modules[kModule_sabattier_paper].selected,
                  mods[0]);
        CHECK_MSG(both.modules[kModule_sabattier_paper].values == p.values, mods[0] + ": baked values like alone");
    }
    PreviewTables t;
    CHECK(!pack.bake("warm400", "neutral", 5503.0, t, err, with_modules({"sabattier-papier"})));
    CHECK(err == "Toning and Sabattier on paper need a black-and-white paper");
    CHECK(!pack.bake("warm400", "neutral", 5503.0, t, err, with_modules({"sabattier-film", "sabattier-papier"})));
    CHECK(err == "Toning and Sabattier on paper need a black-and-white paper");
    const PreviewTables plain = bake("warm400", "neutral", {});
    CHECK(!plain.modules[kModule_sabattier_film].selected && !plain.modules[kModule_sabattier_paper].selected);
}

// --- Toning directly at baking (carry-over from the review of Plan 3, task 1) -------------------------------------
// The text value toning.toner is set by a recipe via moduleValues since R46
// (pack_module_values_all_kinds_match_lab). Part 1 shows its effect via the variants from creative.json (selen,
// sepia, eisenblau): paper_view at silver density 1 becomes warmer with sepia (R − B rises), cooler with iron blue
// (B − R rises), selenium changes little; strength 0 leaves paper_view bit-identical to without toning.

namespace {

// RGB from paper_view (3, N, fp16) at the silver density d (axis 0 … D_max · 1.05)
std::array<float, 3> paper_rgb(const PreviewTables& t, double d) {
    const Table* pv = t.table("paper_view");
    if (!pv || pv->shape.size() != 2 || pv->shape[0] != 3) return {0.0f, 0.0f, 0.0f};
    const int n = pv->shape[1];
    const int j = int(std::lround(d / (double(t.paper_dmax) * 1.05) * (n - 1)));
    return {half_to_float(pv->data[size_t(j)]), half_to_float(pv->data[size_t(n + j)]),
            half_to_float(pv->data[size_t(2 * n + j)])};
}

}  // namespace

TEST(pack_bake_toning_toner) {
    if (!std::ifstream(std::string(kPackDir) + "/index.json")) SKIP(std::string(kPackDir) + "/index.json is missing");
    Pack pack;
    std::string err;
    CHECK_MSG(pack.open(kPackDir, err), err);
    auto bake = [&](std::vector<std::string> mods, std::vector<std::pair<std::string, double>> values = {}) {
        PreviewTables t;
        CHECK_MSG(pack.bake("bwneutral400", "baryta-glossy", 5503.0, t, err, with_modules(std::move(mods), values)), err);
        return t;
    };
    const PreviewTables plain = bake({}), selen = bake({"selen"}), sepia = bake({"sepia"}), blau = bake({"eisenblau"});
    const auto p = paper_rgb(plain, 1.0), se = paper_rgb(selen, 1.0);
    const auto sp = paper_rgb(sepia, 1.0), eb = paper_rgb(blau, 1.0);
    std::printf("    D = 1: without %.4f %.4f %.4f, selen %.4f %.4f %.4f, sepia %.4f %.4f %.4f,"
                " eisenblau %.4f %.4f %.4f\n",
                p[0], p[1], p[2], se[0], se[1], se[2], sp[0], sp[1], sp[2], eb[0], eb[1], eb[2]);
    // Linear RGB, iron blue lies below 0 in red: difference red − blue instead of ratio
    const float rb = p[0] - p[2];
    CHECK_MSG(sp[0] - sp[2] > rb + 0.1f, "sepia: warmer");
    CHECK_MSG(eb[2] - eb[0] > -rb + 0.1f, "eisenblau: cooler");
    CHECK_MSG(std::fabs(se[0] - se[2] - rb) < std::fabs(sp[0] - sp[2] - rb), "selen: toned less than sepia");
    CHECK_MSG(std::fabs(se[0] - p[0]) + std::fabs(se[1] - p[1]) + std::fabs(se[2] - p[2]) > 1e-3f, "selen: effect");
    // Strength 0: no converted density, paper_view like without toning (all three compounds)
    for (const char* v : {"selen", "sepia", "eisenblau"}) {
        const PreviewTables zero = bake({v}, {{"toning.strength", 0.0}});
        CHECK_MSG(zero.table("paper_view") && plain.table("paper_view") &&
                      zero.table("paper_view")->data == plain.table("paper_view")->data,
                  std::string(v) + ": strength 0 like without toning");
    }
}

// Part 2 (from task 8): bake_from_pack_toning directly with a constructed paper (output.json and arrays) and
// own text values. Silver neutral (density 1 per wavelength), paper base 0, surface reflection 0.04,
// view_weights as the mean over blue (< 500 nm), green (500 … 595 nm) and red (≥ 600 nm), toRgb = identity matrix.
// paper_view then follows by hand: R(λ) = 10^(−(D_silver + cover · D_tone · e_toner(λ) + D_white · e_ironblue(λ))) ·
// (1 − s) + s, averaged per band. Without B&W paper the engine's message comes verbatim.

namespace nlg::preview {
bool bake_from_pack_toning(const BakeContext&, const nlg::json::Value&, ModuleBakeOut&, std::string&);
}

namespace {

const char* const kToningWrites[] = {"paper_view"};
const ModuleBakeInfo kToningBake{kModule_toning, "toning", "toning", BakeSite::Output, nullptr, nullptr, 0,
                                 kToningWrites, 1, &bake_from_pack_toning, nullptr};
constexpr int kToneNW = 81;
constexpr double kToneDmax = 2.0, kToneRs = 0.04;

int tone_band(int i) { return i < 24 ? 2 : i < 44 ? 1 : 0; }  // 380 + 5 · i nm → channel (0 = red, 2 = blue)

// Spectra of the compounds by hand (docs/13 §6.3, like lab modules/toning/lab.py SPECTRA), normalized to 1 at 550 nm
std::vector<double> tone_spectrum(const std::string& toner) {
    std::vector<double> e(kToneNW);
    for (int i = 0; i < kToneNW; ++i) {
        const double l = 380.0 + 5.0 * i;
        if (toner == "selen")
            e[size_t(i)] = 0.95 + 0.12 * std::exp(-std::pow((l - 560.0) / 60.0, 2)) + 0.08 * (550.0 - l) / 170.0;
        else if (toner == "sepia")
            e[size_t(i)] = 0.45 + 1.4 * std::exp(-(l - 400.0) / 110.0);
        else
            e[size_t(i)] = 0.12 + 1.2 * std::exp(-std::pow((l - 640.0) / 115.0, 2));
    }
    const double at550 = e[34];
    for (double& x : e) x /= at550;
    return e;
}

// Error cases of the input for bake_toning: core paper_view is missing or paper_dyes is not two-dimensional
enum class ToneMissing { None, PaperView, PaperDyes };

// paper_view (3, N) from bake_from_pack_toning with the values values_json; empty on error (message in err)
std::vector<float> bake_toning(const char* values_json, const std::string& kind, std::string& err,
                               ToneMissing missing = ToneMissing::None) {
    nlg::json::Value v, output;
    CHECK_MSG(nlg::json::parse(values_json, v, err), err);
    CHECK_MSG(nlg::json::parse(R"({"paper": {"dmax": 2.0, "rSurface": 0.04,
        "toRgb": [[1, 0, 0], [0, 1, 0], [0, 0, 1]]}})", output, err), err);
    std::map<std::string, Array> arrays;
    arrays["paper_dyes"] = {{3, kToneNW}, std::vector<double>(3 * kToneNW, 0.0)};
    for (int i = 0; i < kToneNW; ++i) arrays["paper_dyes"].data[size_t(i)] = 1.0;
    if (missing == ToneMissing::PaperDyes) arrays["paper_dyes"].shape = {3 * kToneNW};
    arrays["paper_base"] = {{kToneNW}, std::vector<double>(kToneNW, 0.0)};
    int n_band[3] = {0, 0, 0};
    for (int i = 0; i < kToneNW; ++i) ++n_band[tone_band(i)];
    arrays["view_weights"] = {{kToneNW, 3}, std::vector<double>(3 * kToneNW, 0.0)};
    for (int i = 0; i < kToneNW; ++i)
        arrays["view_weights"].data[size_t(i) * 3 + tone_band(i)] = 1.0 / n_band[tone_band(i)];
    PreviewTables t;
    if (missing != ToneMissing::PaperView)  // core paper_view: axes of the toning
        put_table(t, "paper_view", {3, 1024}, std::vector<double>(3 * 1024, 0.0));
    const nlg::json::Value none;
    const std::vector<double> w;
    const BakeContext ctx{.film = none,
                          .output = &output,
                          .pair = &none,
                          .kind = kind,
                          .width_px = 1440,
                          .height_px = 1080,
                          .um_per_px = 25.0f,
                          .h_white = 1.0,
                          .h_mid_box = 1.0,
                          .f_number = 0.0,
                          .shutter_s = 1.0 / 125,
                          .weights = w,
                          .output_array = [&](const char* n) -> const Array& { return arrays.at(n); },
                          .so_far = t};
    ModuleBakeOut out(kToningBake, t);
    err.clear();
    if (!bake_from_pack_toning(ctx, v, out, err)) return {};
    const Table* pv = t.table("paper_view");
    CHECK(pv && pv->shape == (std::vector<int>{3, 1024}) && t.modules[kModule_toning].selected);
    if (!pv || pv->shape.size() != 2) return {};
    std::vector<float> r(pv->data.size());
    for (size_t i = 0; i < r.size(); ++i) r[i] = half_to_float(pv->data[i]);
    return r;
}

// Expected paper_view by hand: components (silver, toning, paper white) per density d
template <typename Comp>
double tone_expected(const std::vector<double>& e_toner, int c, double d, Comp comp) {
    const auto eb = tone_spectrum("eisenblau");
    const std::array<double, 3> k = comp(d);
    double sum = 0.0;
    int n = 0;
    for (int i = 0; i < kToneNW; ++i) {
        if (tone_band(i) != c) continue;
        sum += std::pow(10.0, -(k[0] + k[1] * e_toner[size_t(i)] + k[2] * eb[size_t(i)])) * (1.0 - kToneRs) + kToneRs;
        ++n;
    }
    return sum / n;
}

}  // namespace

TEST(pack_bake_toning_direct) {
    std::string err;
    struct Case {
        const char* name;
        const char* values;
        std::function<std::array<double, 3>(double)> comp;
    };
    const Case cases[] = {
        // Sepia without partial bleach, strength 1: all silver becomes sulfide (covers 0.9)
        {"sepia", R"({"toner": "sepia", "strength": 1.0, "bleach": 1.0})",
         [](double d) { return std::array<double, 3>{0.0, 0.9 * d, 0.0}; }},
        // Sepia with partial bleach 0.25: only thin silver, share e^(−d / (0.08 + 4 · 0.25²))
        {"sepia", R"({"toner": "sepia", "strength": 1.0, "bleach": 0.25})",
         [](double d) {
             const double f = std::exp(-d / (0.08 + 4.0 * 0.0625));
             return std::array<double, 3>{d * (1.0 - f), 0.9 * d * f, 0.0};
         }},
        // Selenium 0.5: dense areas first, f = 1 − e^(−1.5 · d), selenide covers 1.15
        {"selen", R"({"toner": "selen", "strength": 0.5, "bleach": 1.0})",
         [](double d) {
             const double f = 1.0 - std::exp(-1.5 * d);
             return std::array<double, 3>{d * (1.0 - f), 1.15 * d * f, 0.0};
         }},
        // Iron blue 0.7: uniform, covers 1.3, paper white 0.014 · e_ironblue
        {"eisenblau", R"({"toner": "eisenblau", "strength": 0.7, "bleach": 1.0})",
         [](double d) { return std::array<double, 3>{0.3 * d, 1.3 * 0.7 * d, 0.014}; }},
    };
    for (const Case& c : cases) {
        const auto pv = bake_toning(c.values, "paper", err);
        CHECK_MSG(!pv.empty(), std::string(c.name) + ": " + err);
        if (pv.empty()) continue;
        const int n = int(pv.size() / 3);
        const auto e = tone_spectrum(c.name);
        double worst = 0.0;
        for (int j = 0; j < n; ++j) {
            const double d = kToneDmax * 1.05 * j / (n - 1);
            for (int ch = 0; ch < 3; ++ch) {
                const double want = tone_expected(e, ch, d, c.comp), got = pv[size_t(ch) * n + j];
                worst = std::max(worst, std::fabs(got - want) / std::max(1e-2, want));
            }
        }
        CHECK_MSG(worst < 1e-3, std::string(c.values) + ": paper_view as by hand");
        const int j1 = int(std::lround(1.0 / (kToneDmax * 1.05) * (n - 1)));  // D = 1
        std::printf("    %s: max. rel. deviation %.1e, D = 0: %.4f %.4f %.4f, D = 1: %.4f %.4f %.4f\n", c.values,
                    worst, pv[0], pv[size_t(n)], pv[size_t(2 * n)], pv[size_t(j1)], pv[size_t(n + j1)],
                    pv[size_t(2 * n + j1)]);
    }
    // Effect of the text value: sepia warms, iron blue cools and tints the paper white, selenium leaves it neutral
    const auto sp = bake_toning(R"({"toner": "sepia", "strength": 1.0, "bleach": 1.0})", "paper", err);
    const auto eb = bake_toning(R"({"toner": "eisenblau", "strength": 0.7, "bleach": 1.0})", "paper", err);
    const auto se = bake_toning(R"({"toner": "selen", "strength": 0.5, "bleach": 1.0})", "paper", err);
    CHECK(!sp.empty() && !eb.empty() && !se.empty());
    if (!sp.empty() && !eb.empty() && !se.empty()) {
        const size_t n = sp.size() / 3, j1 = size_t(std::lround(1.0 / (kToneDmax * 1.05) * (n - 1)));
        CHECK_MSG(sp[j1] > sp[2 * n + j1], "sepia: red above blue at D = 1");
        CHECK_MSG(eb[2 * n + j1] > eb[j1], "eisenblau: blue above red at D = 1");
        CHECK_MSG(eb[2 * n] > eb[0], "eisenblau: paper white bluish");
        CHECK_MSG(se[0] == se[n] && se[n] == se[2 * n], "selen: paper white neutral");
    }
    // Without B&W paper: error with the engine's message, no table
    CHECK(bake_toning(R"({"toner": "selen", "strength": 0.5, "bleach": 1.0})", "scan", err).empty());
    CHECK(err == "Toning and Sabattier on paper need a black-and-white paper");
    // Without core paper_view or with a wrongly shaped paper_dyes: error with the engine's message
    for (ToneMissing m : {ToneMissing::PaperView, ToneMissing::PaperDyes}) {
        CHECK(bake_toning(R"({"toner": "selen", "strength": 0.5, "bleach": 1.0})", "paper", err, m).empty());
        CHECK_MSG(err == "Toning: paper_view or paper_dyes is missing", err);
    }
}

// From task 8 via the generated table: toning (output) selects and bakes paper_view; two tonings in the recipe: the
// first one acts (paper_view like the first alone), in both orders. The light sources (exposure) are selected as soon as
// a block is in the recipe; without blocks none of the four modules is selected.
TEST(pack_module_selection_toning_and_lights) {
    Pack pack;
    std::string err;
    CHECK_MSG(pack.open(kPackDir, err), err);
    auto bake = [&](const char* film, const char* output, std::vector<std::string> mods) {
        PreviewTables t;
        CHECK_MSG(pack.bake(film, output, 5503.0, t, err, with_modules(std::move(mods))), err);
        return t;
    };
    auto view = [](const PreviewTables& t) {
        const Table* pv = t.table("paper_view");
        return pv ? pv->data : std::vector<uint16_t>{};
    };
    const PreviewTables plain = bake("bwneutral400", "baryta-glossy", {});
    const PreviewTables selen = bake("bwneutral400", "baryta-glossy", {"selen"});
    const PreviewTables sepia = bake("bwneutral400", "baryta-glossy", {"sepia"});
    CHECK(selen.modules[kModule_toning].selected && selen.modules[kModule_toning].values.empty());
    CHECK(!view(selen).empty() && view(selen) != view(plain) && view(selen) != view(sepia));
    const PreviewTables ss = bake("bwneutral400", "baryta-glossy", {"selen", "sepia"});
    const PreviewTables ps = bake("bwneutral400", "baryta-glossy", {"sepia", "selen"});
    CHECK_MSG(view(ss) == view(selen), "selen, sepia: like selen alone");
    CHECK_MSG(view(ps) == view(sepia), "sepia, selen: like sepia alone");
    PreviewTables t;
    CHECK(!pack.bake("warm400", "neutral", 5503.0, t, err, with_modules({"selen"})));
    CHECK(err == "Toning and Sabattier on paper need a black-and-white paper");
    const PreviewTables lights = bake("warm400", "neutral", {"aura135", "flou1-4", "patina35"});
    for (int k : {kModule_glow, kModule_diffusion, kModule_veil})
        CHECK_MSG(lights.modules[size_t(k)].selected && lights.modules[size_t(k)].values.empty(),
                  "Light source " + std::to_string(k) + " selected");
    CHECK(lights.scene_ops.size() == 3);
    const PreviewTables none = bake("warm400", "neutral", {});
    for (int k : {kModule_glow, kModule_diffusion, kModule_veil, kModule_toning})
        CHECK_MSG(!none.modules[size_t(k)].selected && !plain.modules[size_t(k)].selected,
                  "Module " + std::to_string(k) + " off without selection");
    CHECK(none.scene_ops.empty());
}

TEST(pack_module_bake_out_rejects_undeclared) {
    PreviewTables t;
    std::string err;
    ModuleBakeOut leak(kTestBakes[1], t);
    CHECK(!leak.put_table("print_ev", {1, 1, 1}, {0.0}, err) && err.find("print_ev") != std::string::npos);
    CHECK(!t.table("print_ev"));
    err.clear();
    CHECK(!leak.scene_ops(err) && err.find("scene_ops") != std::string::npos);
    CHECK_MSG(leak.put_table("leak", {1, 1, 2}, {0.5, 2.0}, err), err);
    CHECK(t.table("leak") && half_to_float(t.table("leak")->data[1]) == 2.0f);
    CHECK(t.modules[kModule_light_leak].selected);
    ModuleBakeOut grad(kTestBakes[0], t);
    const float rgb[3] = {1.0f, 2.0f, 3.0f};
    grad.set("rgb", rgb, 3);
    CHECK(grad.error().empty() && t.modules[kModule_graduated].values[4] == 3.0f);
    grad.set("gibtsnicht", 1.0f);
    CHECK(grad.error().find("gibtsnicht") != std::string::npos);
    ModuleBakeOut grad2(kTestBakes[0], t);
    grad2.set("rgb", 1.0f);  // wrong length
    CHECK(grad2.error().find("rgb") != std::string::npos);
}

// --- Dodge and burn directly at baking (carry-over from the review of task 5) ------------------------------
// Brush strokes (strokes) and edges (edges) are set by a recipe via moduleValues since R46 (comparison with the lab:
// pack_bake_dodge_strokes_from_recipe_matches_lab). This test bakes with bake_from_pack_dodge and own values: a
// stroke acts at its position and only there,
// edges = "left" only at the left edge. For the blocks from creative.json the table is the same as from Pack::bake.

namespace nlg::preview {
bool bake_from_pack_dodge(const BakeContext&, const nlg::json::Value&, ModuleBakeOut&, std::string&);
}

namespace {

const char* const kDodgeWrites[] = {"print_ev"};
const ModuleBakeInfo kDodgeBake{kModule_dodge, "dodge", "dodge-burn", BakeSite::Output, nullptr, nullptr, 0,
                                kDodgeWrites, 1, &bake_from_pack_dodge, nullptr};

// Bake print_ev with own values (image 1440 × 1080 px at 25 µm), result (h/4, w/4) in EV; empty on error
std::vector<float> bake_dodge(const char* values_json, int& h4, int& w4, float& mm4) {
    nlg::json::Value v;
    std::string err;
    CHECK_MSG(nlg::json::parse(values_json, v, err), err);
    PreviewTables t;
    const nlg::json::Value none;
    const std::string kind = "scan";
    const std::vector<double> w;
    const BakeContext ctx{none, nullptr, nullptr, kind, 1440, 1080, 25.0f, 1.0, 1.0, 0.0, 1.0 / 125, w, {}, {}, {}, {},
                          {}, t};
    ModuleBakeOut out(kDodgeBake, t);
    CHECK_MSG(bake_from_pack_dodge(ctx, v, out, err), err);
    const Table* pe = t.table("print_ev");
    CHECK(pe && pe->shape == (std::vector<int>{1, 270, 360}));
    if (!pe || pe->shape.size() != 3) return {};
    h4 = pe->shape[1];
    w4 = pe->shape[2];
    mm4 = 25.0f * 1440 / w4 / 1000.0f;
    std::vector<float> ev(pe->data.size());
    for (size_t i = 0; i < ev.size(); ++i) ev[i] = half_to_float(pe->data[i]);
    return ev;
}

}  // namespace

TEST(pack_bake_dodge_strokes_and_edges) {
    int h4 = 0, w4 = 0;
    float mm = 0.0f;
    auto x_mm = [&](int j) { return (j + 0.5f - w4 / 2.0f) * mm; };  // image center = 0, y upward (like creative.cpp)
    auto y_mm = [&](int i) { return (h4 / 2.0f - i - 0.5f) * mm; };
    // A stroke from (0, 0) to (2, 0) mm, radius 3 mm, edge 2 mm, −0.5 EV (dodge), without edge gradient: full up to
    // 2 mm distance from the segment, 0 from 4 mm
    const auto s = bake_dodge(R"({"edgeEv": 0.0, "edgeWidthMm": 6.0, "edges": "all", "strokes": [{"points": [[0.0, 0.0],
        [2.0, 0.0]], "radiusMm": 3.0, "edgeMm": 2.0, "ev": -0.5}]})", h4, w4, mm);
    CHECK(!s.empty());
    int inside = 0, outside = 0;
    bool ok_in = true, ok_out = true;
    for (int i = 0; i < h4 && !s.empty(); ++i)
        for (int j = 0; j < w4; ++j) {
            const float x = x_mm(j), y = y_mm(i), e = s[size_t(i) * w4 + j];
            const float dx = x < 0.0f ? -x : x > 2.0f ? x - 2.0f : 0.0f, d = std::hypot(dx, y);
            if (d < 1.9f) {
                ++inside;
                ok_in = ok_in && std::fabs(e + 0.5f) < 1e-3f;
            } else if (d > 4.1f) {
                ++outside;
                ok_out = ok_out && e == 0.0f;
            }
        }
    CHECK_MSG(ok_in && inside > 100, "Stroke: −0.5 EV at its position");
    CHECK_MSG(ok_out && outside > 1000, "Stroke: 0 outside");
    CHECK(!s.empty() && s[size_t(h4 / 2) * w4 + w4 / 2] < -0.45f && s[0] == 0.0f);  // image center on the stroke, corner
    std::printf("    Stroke: %d pixels with −0.5 EV, %d pixels with 0\n", inside, outside);

    // Stroke 5 mm above the center, from (0, 5) to (2, 5) mm, +0.5 EV: y points up, the stroke lies in the upper
    // half of the image (row 5 mm above the center) and not mirrored below
    const auto up = bake_dodge(R"({"edgeEv": 0.0, "edgeWidthMm": 6.0, "edges": "all", "strokes": [{"points": [[0.0, 5.0],
        [2.0, 5.0]], "radiusMm": 3.0, "edgeMm": 2.0, "ev": 0.5}]})", h4, w4, mm);
    CHECK(!up.empty());
    if (!up.empty()) {
        const int row_up = int(std::lround(h4 / 2.0f - 5.0f / mm - 0.5f));    // y = +5 mm
        const int row_down = int(std::lround(h4 / 2.0f + 5.0f / mm - 0.5f));  // y = −5 mm
        const int col = int(std::lround(w4 / 2.0f + 1.0f / mm - 0.5f));       // x = 1 mm
        CHECK(row_up < h4 / 2 && row_down > h4 / 2);
        CHECK_MSG(std::fabs(up[size_t(row_up) * w4 + col] - 0.5f) < 1e-3f, "Stroke above: +0.5 EV at y = +5 mm");
        CHECK_MSG(up[size_t(row_down) * w4 + col] == 0.0f, "Stroke above: 0 at y = −5 mm");
        CHECK_MSG(up[size_t(h4 / 2) * w4 + col] == 0.0f, "Stroke above: 0 in the image center (5 mm > 4 mm)");
        std::printf("    Stroke above: row %d (y = +5 mm) %.3f EV, row %d (y = −5 mm) %.3f EV\n", row_up,
                    up[size_t(row_up) * w4 + col], row_down, up[size_t(row_down) * w4 + col]);
    }

    // Edge left, +1 EV, 4 mm wide: at the left edge ≈ 1, from 4 mm from the left edge 0 (also top, bottom, right)
    const auto l = bake_dodge(R"({"edgeEv": 1.0, "edgeWidthMm": 4.0, "edges": "left", "strokes": []})", h4, w4, mm);
    CHECK(!l.empty());
    bool left_ok = true, rest_ok = true;
    for (int i = 0; i < h4 && !l.empty(); ++i) {
        left_ok = left_ok && l[size_t(i) * w4] > 0.99f;
        for (int j = 0; j < w4; ++j)
            if (x_mm(j) + w4 * mm / 2.0f > 4.05f) rest_ok = rest_ok && l[size_t(i) * w4 + j] == 0.0f;
    }
    CHECK_MSG(left_ok, "edges left: left edge +1 EV");
    CHECK_MSG(rest_ok, "edges left: 0 from 4 mm from the left edge");
    // All edges: left and right on; top and bottom (top-bottom): left off, top and bottom on
    const auto a = bake_dodge(R"({"edgeEv": 1.0, "edgeWidthMm": 4.0, "edges": "all", "strokes": []})", h4, w4, mm);
    const auto tb = bake_dodge(R"({"edgeEv": 1.0, "edgeWidthMm": 4.0, "edges": "top-bottom", "strokes": []})", h4, w4, mm);
    CHECK(!a.empty() && a[size_t(h4 / 2) * w4 + w4 - 1] > 0.99f && a[size_t(h4 / 2) * w4] > 0.99f);
    CHECK(!tb.empty() && tb[size_t(h4 / 2) * w4] == 0.0f && tb[w4 / 2] > 0.99f && tb[size_t(h4 - 1) * w4 + w4 / 2] > 0.99f);
    // Stroke and edge add up
    const auto both = bake_dodge(R"({"edgeEv": 1.0, "edgeWidthMm": 4.0, "edges": "left", "strokes": [{"points":
        [[0.0, 0.0], [2.0, 0.0]], "radiusMm": 3.0, "edgeMm": 2.0, "ev": -0.5}]})", h4, w4, mm);
    bool sum_ok = !both.empty() && both.size() == s.size() && both.size() == l.size();
    for (size_t i = 0; sum_ok && i < both.size(); ++i) sum_ok = std::fabs(both[i] - (s[i] + l[i])) < 2e-3f;
    CHECK_MSG(sum_ok, "Stroke + edge");

    // Blocks from creative.json (with moduleValues): the same table as from Pack::bake. Since the move (task 6)
    // Pack::bake itself calls bake_from_pack_dodge; the comparison therefore only checks the wiring (values from
    // creative.json and moduleValues, image size, bake site). That the table is the same as from the old block in
    // Pack::bake is shown by pack_bake_darkroom_matches_lab (comparison with the lab baking, mod_ref).
    nlg::json::Value creative;
    if (!load_creative(creative)) return;
    Pack pack;
    std::string err;
    CHECK_MSG(pack.open(kPackDir, err), err);
    using Values = std::vector<std::pair<std::string, double>>;
    for (const auto& [id, values] : std::vector<std::pair<std::string, Values>>{
             {"rand-nachbelichten", {}},
             {"himmel-nachbelichten", {}},
             {"pinsel", {{"dodge-burn.edgeEv", -0.8}, {"dodge-burn.edgeWidthMm", 3.0}}}}) {
        PreviewTables baked;
        CHECK_MSG(pack.bake("warm400", "neutral", 5503.0, baked, err, with_modules({id}, values)), err);
        nlg::json::Value v;
        for (const auto& e : creative["modules"].array)
            if (e["id"].str() == id) v = e["values"];
        for (const auto& [key, val] : values)
            for (auto& [name, x] : v.object)
                if (name == key.substr(key.find('.') + 1)) x.number = val;
        PreviewTables direct;
        const nlg::json::Value none;
        const std::string kind = "neutral";
        const std::vector<double> w;
        const BakeContext ctx{none, nullptr, nullptr, kind, baked.width_px, baked.height_px, baked.um_per_px, 1.0, 1.0,
                              0.0, 1.0 / 125, w, {}, {}, {}, {}, {}, direct};
        ModuleBakeOut out(kDodgeBake, direct);
        CHECK_MSG(bake_from_pack_dodge(ctx, v, out, err), err);
        const Table* pe = baked.table("print_ev");
        const Table* de = direct.table("print_ev");
        CHECK_MSG(pe && de && pe->shape == de->shape && pe->data == de->data, id + ": print_ev as from Pack::bake");
        if (pe) std::printf("    %s: print_ev %d × %d as from Pack::bake\n", id.c_str(), pe->shape[2], pe->shape[1]);
    }
    // Pack::bake bakes dodge and burn via the generated bake table with the same function (site output)
    const ModuleBakeInfo* gen = generated_bake_table().by_id("dodge");
    CHECK(gen && gen->site == BakeSite::Output && gen->fn == &bake_from_pack_dodge && gen->writes_count == 1);
}

namespace {

// JSON text of a value (for parse_adjust from the shared cases)
std::string dump(const nlg::json::Value& v) {
    using T = nlg::json::Value::Type;
    auto quote = [](const std::string& s) {
        std::string r = "\"";
        for (char c : s) r += (c == '"' || c == '\\') ? std::string("\\") + c : std::string(1, c);
        return r + "\"";
    };
    switch (v.type) {
        case T::Null: return "null";
        case T::Bool: return v.boolean ? "true" : "false";
        case T::Number: {
            char buf[32];
            std::snprintf(buf, sizeof buf, "%.17g", v.number);
            return buf;
        }
        case T::String: return quote(v.string);
        case T::Array: {
            std::string r = "[";
            for (size_t i = 0; i < v.array.size(); ++i) r += (i ? ", " : "") + dump(v.array[i]);
            return r + "]";
        }
        case T::Object: {
            std::string r = "{";
            for (size_t i = 0; i < v.object.size(); ++i)
                r += (i ? ", " : "") + quote(v.object[i].first) + ": " + dump(v.object[i].second);
            return r + "}";
        }
    }
    return "null";
}

// Equal JSON values (objects in the same order, numbers exact)
bool same_json(const nlg::json::Value& a, const nlg::json::Value& b) {
    using T = nlg::json::Value::Type;
    if (a.type != b.type) return false;
    switch (a.type) {
        case T::Null: return true;
        case T::Bool: return a.boolean == b.boolean;
        case T::Number: return a.number == b.number;
        case T::String: return a.string == b.string;
        case T::Array:
            if (a.array.size() != b.array.size()) return false;
            for (size_t i = 0; i < a.array.size(); ++i)
                if (!same_json(a.array[i], b.array[i])) return false;
            return true;
        case T::Object:
            if (a.object.size() != b.object.size()) return false;
            for (size_t i = 0; i < a.object.size(); ++i)
                if (a.object[i].first != b.object[i].first || !same_json(a.object[i].second, b.object[i].second))
                    return false;
            return true;
    }
    return false;
}

}  // namespace

// Block value as a list (R46): one brush stroke from the recipe (moduleValues) against the lab baking (pack_ref
// warm400_pinsel_strich in run_tests.sh). The stroke exists only once: case pinsel_strich_backen in
// lab/tests/data/module_values_cases.json (on the device pack_ref/module_values/cases.json). The stroke acts: without
// it print_ev of the brush is 0 everywhere.
TEST(pack_bake_dodge_strokes_from_recipe_matches_lab) {
    std::string cases_text, err;
    nlg::json::Value cases;
    CHECK_MSG(read_file(std::string(kRefDir) + "/module_values/cases.json", cases_text),
              "module_values/cases.json is missing");
    CHECK_MSG(nlg::json::parse(cases_text, cases, err), err);
    const nlg::json::Value* c = cases["cases"].find("pinsel_strich_backen");
    CHECK_MSG(c != nullptr, "Case pinsel_strich_backen is missing");
    if (c == nullptr) return;
    const std::string text = R"({"modules": )" + dump((*c)["modules"]) + R"(, "moduleValues": )" +
                             dump((*c)["moduleValues"]) + "}";
    BakeOptions o;
    CHECK_MSG(parse_adjust(text, o, err), err);
    CHECK(o.module_values.size() == 1 && o.module_values[0].second.is_array());
    CHECK_MSG(std::ifstream(std::string(kRefDir) + "/warm400_pinsel_strich/manifest.json").good(),
              "Reference warm400_pinsel_strich is missing");
    compare_modules("warm400_pinsel_strich", "warm400", "neutral", 5503.0, o);
    Pack pack;
    CHECK_MSG(pack.open(kPackDir, err), err);
    PreviewTables with, without;
    CHECK_MSG(pack.bake("warm400", "neutral", 5503.0, with, err, o), err);
    CHECK_MSG(pack.bake("warm400", "neutral", 5503.0, without, err, with_modules({"pinsel"})), err);
    const Table *a = with.table("print_ev"), *b = without.table("print_ev");
    CHECK(a && b);
    if (!a || !b) return;
    float lo = 0.0f, plain = 0.0f;
    for (uint16_t h : a->data) lo = std::min(lo, half_to_float(h));
    for (uint16_t h : b->data) plain = std::max(plain, std::fabs(half_to_float(h)));
    CHECK_MSG(lo < -0.69f && plain == 0.0f, "Brush stroke acts");
    std::printf("    Brush stroke: print_ev min %.3f EV, without stroke max |%.3f| EV\n", double(lo), double(plain));
}

// Block values of all kinds (R46): the shared cases (lab/tests/data/module_values_cases.json, uploaded by run_tests.sh as
// pack_ref/module_values/cases.json) through parse_adjust and resolve_selection. Result like the resolution
// of the lab (resolved.json): same modules and values, for errors the same message (with the substring of the case).
TEST(pack_module_values_all_kinds_match_lab) {
    const std::string dir = std::string(kRefDir) + "/module_values";
    std::string cases_text, resolved_text, err;
    CHECK_MSG(read_file(dir + "/cases.json", cases_text) && read_file(dir + "/resolved.json", resolved_text),
              "module_values: cases.json or resolved.json is missing");
    nlg::json::Value cases, resolved, creative;
    CHECK_MSG(nlg::json::parse(cases_text, cases, err), err);
    CHECK_MSG(nlg::json::parse(resolved_text, resolved, err), err);
    if (!load_creative(creative)) return;
    const ModuleBakeTable table = generated_bake_table();
    int ok = 0, failed = 0;
    for (const auto& [name, c] : cases["cases"].object) {
        const nlg::json::Value& lab = resolved[name];
        CHECK_MSG(lab.is_object(), name + ": is missing in resolved.json");
        const std::string text = R"({"modules": )" + dump(c["modules"]) + R"(, "moduleValues": )" +
                                 dump(c["moduleValues"]) + "}";
        BakeOptions o;
        std::vector<ModuleSelection> sel;
        std::string e;
        const bool good = parse_adjust(text, o, e) && resolve_selection(creative, o, sel, e);
        if (const nlg::json::Value* want = lab.find("error")) {
            CHECK_MSG(!good, name + ": error expected");
            CHECK_MSG(e == want->str(), name + ": \"" + e + "\" instead of \"" + want->str() + "\"");
            CHECK_MSG(e.find(c["error"].str()) != std::string::npos, name + ": " + e);
            ++failed;
            continue;
        }
        CHECK_MSG(good, name + ": " + e);
        CHECK_MSG(c.find("expect") != nullptr, name + ": case without expect, lab without error");
        const auto& mods = lab["modules"].array;
        CHECK_MSG(sel.size() == mods.size(), name + ": number of modules");
        for (size_t i = 0; i < sel.size() && i < mods.size(); ++i) {
            const ModuleBakeInfo* info = table.by_module(sel[i].module);
            CHECK_MSG(info && mods[i][0].str() == info->id, name + ": module " + mods[i][0].str());
            CHECK_MSG(same_json(sel[i].values, mods[i][1]),
                      name + ": values " + dump(sel[i].values) + " instead of " + dump(mods[i][1]));
        }
        ++ok;
    }
    CHECK(ok >= 6 && failed >= 5);
    std::printf("    %d cases resolved, %d errors as in the lab\n", ok, failed);
}

// Module ID without variant (Plan 4b, task 2): "modules": ["graduated"] yields the default values of the module
// (ModuleBakeInfo::defaults from module.yaml) and thus the same baked values as a toy variant with exactly these
// values. Non-selectable modules and unknown IDs with fixed messages (word for word in the lab, test_resolve_selection_messages).
TEST(pack_module_selection_without_variant) {
    using nlg::json::Value;
    nlg::json::Value creative;
    if (!load_creative(creative)) return;
    const ModuleBakeTable gen = generated_bake_table();
    const ModuleBakeInfo* info = gen.by_id("graduated");
    CHECK_MSG(info && info->defaults, "graduated without default values");
    if (!info || !info->defaults) return;
    Value defaults;
    std::string err;
    CHECK_MSG(nlg::json::parse(info->defaults, defaults, err), err);
    CHECK(defaults["angleDeg"].num(-1.0) == 0.0 && defaults["hardness"].str() == "weich" &&
          defaults["reverse"].type == Value::Type::Bool);
    // Resolution: module ID and toy variant (own entry in creative.json with the default values) equal
    Value edited = creative;
    Value play;
    play.type = Value::Type::Object;
    auto text = [](const char* s) {
        Value v;
        v.type = Value::Type::String;
        v.string = s;
        return v;
    };
    play.object = {{"id", text("spiel-verlauf")}, {"plugin", text("graduated")}, {"module", text("graduated")},
                   {"values", defaults}};
    for (auto& [k, v] : edited.object)
        if (k == "modules") v.array.push_back(play);
    std::vector<ModuleSelection> by_id, by_play;
    CHECK_MSG(resolve_selection(creative, with_modules({"graduated"}), by_id, err), err);
    CHECK_MSG(resolve_selection(edited, with_modules({"spiel-verlauf"}), by_play, err), err);
    CHECK(by_id.size() == 1 && by_play.size() == 1 && by_id[0].module == kModule_graduated);
    if (by_id.size() == 1 && by_play.size() == 1)
        CHECK_MSG(same_json(by_id[0].values, defaults) && same_json(by_id[0].values, by_play[0].values),
                  dump(by_id[0].values));
    CHECK_MSG(resolve_selection(creative, with_modules({"graduated"}, {{"graduated.angleDeg", 30.0}}), by_id, err), err);
    CHECK(by_id.size() == 1 && by_id[0].values["angleDeg"].num() == 30.0 && by_id[0].values["stops"].num() == 2.0);
    // Messages exactly, with the generated and the test table
    for (const ModuleBakeTable* table : {&gen, &kTestTable}) {
        std::vector<ModuleSelection> none;
        CHECK(!resolve_selection(creative, with_modules({"halation"}), none, err, *table));
        CHECK_MSG(err == "Module halation is not selectable", err);
        CHECK(!resolve_selection(creative, with_modules({"gibtsnicht"}), none, err, *table));
        CHECK_MSG(err == "Creative block gibtsnicht not in pack", err);
    }
    // Own default values of the test table
    std::vector<ModuleSelection> test_sel;
    CHECK_MSG(resolve_selection(creative, with_modules({"graduated"}), test_sel, err, kTestTable), err);
    CHECK(test_sel.size() == 1 && test_sel[0].values["angleDeg"].num() == 5.0 && test_sel[0].values.size() == 2);

    // Baking with the pack: module ID against a variant whose values via moduleValues are exactly the default values
    if (!std::ifstream(std::string(kPackDir) + "/index.json")) SKIP(std::string(kPackDir) + "/index.json is missing");
    Pack pack;
    CHECK_MSG(pack.open(kPackDir, err), err);
    std::string plain;
    for (const auto& [k, v] : defaults.object)
        plain += std::string(plain.empty() ? "" : ", ") + "\"graduated." + k + "\": " + dump(v);
    BakeOptions o_id, o_play, o_tabak;
    CHECK_MSG(parse_adjust(R"({"modules": ["graduated"]})", o_id, err), err);
    CHECK_MSG(parse_adjust(R"({"modules": ["verlauf-tabak"], "moduleValues": {)" + plain + "}}", o_play, err), err);
    CHECK_MSG(parse_adjust(R"({"modules": ["verlauf-tabak"]})", o_tabak, err), err);
    PreviewTables t_id, t_play, t_tabak;
    CHECK_MSG(pack.bake("warm400", "neutral", 5503.0, t_id, err, o_id), err);
    CHECK_MSG(pack.bake("warm400", "neutral", 5503.0, t_play, err, o_play), err);
    CHECK_MSG(pack.bake("warm400", "neutral", 5503.0, t_tabak, err, o_tabak), err);
    const ModuleBaked &a = t_id.modules[kModule_graduated], &b = t_play.modules[kModule_graduated];
    CHECK(a.selected && b.selected && !a.values.empty());
    CHECK_MSG(a.values == b.values, "Baked values module ID against toy variant");
    const Table *ta = t_id.table("a_lut_grad"), *tb = t_play.table("a_lut_grad"), *tc = t_tabak.table("a_lut_grad");
    CHECK_MSG(ta && tb && ta->shape == tb->shape && max_rel_diff(*ta, *tb) == 0.0, "a_lut_grad equal");
    // Effect: verlauf-tabak (color tabak instead of neutral) yields a different filter table
    const double effect = ta && tc && ta->shape == tc->shape ? max_rel_diff(*ta, *tc) : 0.0;
    CHECK_MSG(effect > 1e-3, "Default values act differently from verlauf-tabak");
    std::printf("    Module ID graduated: %zu baked values and a_lut_grad like the toy variant, against verlauf-tabak %.2e\n",
                a.values.size(), effect);
}

// read_schema: a plugin that refers to a selectable module is an error (like export_schema in the lab); its
// parameters would otherwise become bake keys
TEST(pack_schema_rejects_selectable_module) {
    using nlg::json::Value;
    Value v;
    std::string err;
    CHECK_MSG(nlg::json::parse(R"({"formatVersion": 2, "mixable": [], "modules": {"graduated": {"plugin": "graduated",
        "params": [{"name": "angle_deg", "path": "angleDeg", "kind": "number", "device": "bake"}]}},
        "plugins": {"graduated": {"id": "nlg.op.graduated", "group": "creative", "module": "graduated"}}})", v, err),
              err);
    std::vector<std::string> keys;
    std::map<std::string, std::pair<double, double>> ranges;
    std::vector<SchemaGroup> groups;
    CHECK(!read_schema(v, keys, ranges, groups, err));
    CHECK_MSG(err == "schema.json: selectable module graduated in the schema; block values come from moduleValues", err);
    CHECK(keys.empty());
    std::printf("    %s\n", err.c_str());
}

// General list checker (check_list, Plan 5b, task 6) with a schema built in the test, a second
// list besides dodge-burn.strokes: messages and success like in the lab (test_generic_list_checker_tmp_module) and in the app
// (ModuleValueCheckTest.genericListSchema). Fields in this order: mode required choice a/b, pts optional 0 … 1
// points in 0 … 1 px, x required number in -1.5 … 2.25.
TEST(pack_list_schema_generic) {
    static const char* const kModes[] = {"a", "b"};
    static const ListField kFields[] = {
        {"mode", ListFieldKind::Enum, false, 0.0, 0.0, 0, 0, "", kModes, 2},
        {"pts", ListFieldKind::Points, true, 0.0, 1.0, 0, 1, "px", nullptr, 0},
        {"x", ListFieldKind::Number, false, -1.5, 2.25, 0, 0, "", nullptr, 0},
    };
    const ListSchema schema{"alpha.marks", 2, "mark", "marks", kFields, 3};
    const std::pair<const char*, const char*> cases[] = {
        {R"([{"x": 0, "mode": "b"}, {"x": 2.25, "mode": "a", "pts": [[0, 1]], "extra": 1}])", ""},
        {"[]", ""},
        {R"([{"x": 0, "mode": "a"}, {"x": 0, "mode": "a"}, {"x": 0, "mode": "a"}])", "alpha.marks: at most 2 marks"},
        {"[1]", "alpha.marks[0]: mark must be an object"},
        {"[{}]", "alpha.marks[0].mode: a or b expected"},
        {R"([{"mode": "a"}])", "alpha.marks[0].x: number in -1.5 to 2.25 expected"},
        {R"([{"x": 3, "mode": "a"}])", "alpha.marks[0].x: number in -1.5 to 2.25 expected"},
        {R"([{"x": "1", "mode": "a"}])", "alpha.marks[0].x: number in -1.5 to 2.25 expected"},
        {R"([{"x": 0}])", "alpha.marks[0].mode: a or b expected"},
        {R"([{"x": 0, "mode": "c"}])", "alpha.marks[0].mode: a or b expected"},
        {R"([{"x": 0, "mode": "a", "pts": [[0, 0], [1, 1]]}])", "alpha.marks[0].pts: 0 to 1 points expected"},
        {R"([{"x": 0, "mode": "a", "pts": null}])", "alpha.marks[0].pts: 0 to 1 points expected"},
        {R"([{"x": 0, "mode": "a", "pts": [[0, 2]]}])", "alpha.marks[0].pts[0]: point [x, y] in 0 to 1 px expected"},
        {R"([{"x": 0, "mode": "a"}, {"x": 0, "mode": "a", "pts": [[0.5]]}])",
         "alpha.marks[1].pts[0]: point [x, y] in 0 to 1 px expected"},
    };
    int n = 0;
    for (const auto& [text, want] : cases) {
        nlg::json::Value v;
        std::string err;
        CHECK_MSG(nlg::json::parse(text, v, err), err);
        const bool ok = check_list(schema.key, v, schema, err);
        CHECK_MSG(ok == (*want == '\0'), text);
        if (!ok) CHECK_MSG(err == want, err + " instead of " + want);
        ++n;
    }
    // Limits in messages: at most three decimal places, without trailing zeros
    CHECK(bound_text(50.0) == "50" && bound_text(-3.0) == "-3" && bound_text(-0.5) == "-0.5" &&
          bound_text(2.25) == "2.25" && bound_text(0.001) == "0.001");
    // The generated schema of the brush strokes
    int count = 0;
    const ListSchema* table = list_schema_table(&count);
    CHECK(count == 1 && std::strcmp(table[0].key, "dodge-burn.strokes") == 0 && table[0].max_items == 16 &&
          table[0].field_count == 5 && std::strcmp(table[0].noun_plural, "strokes") == 0);
    std::printf("    %d cases with own schema as in the lab\n", n);
}

// FILM-09: an array the bake needs but the part lacks gives an error that names it (Pack::bake returns it), not the
// text of std::map::at. A signed test pack without recip cannot be built here, so the lookup is checked directly.
TEST(pack_missing_array_is_named) {
    std::map<std::string, nlg::preview::Array> arrays;
    arrays["d_curves"].shape = {3, 1024};
    CHECK(&nlg::preview::need_array(arrays, "film", "d_curves") == &arrays["d_curves"]);
    std::string what;
    try {
        nlg::preview::need_array(arrays, "film", "recip");
    } catch (const nlg::preview::MissingArray& e) {
        what = e.what();
    }
    CHECK_MSG(what == "film part: array recip is missing", what);
}
