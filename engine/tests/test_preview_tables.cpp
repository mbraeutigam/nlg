// JSON reader and loading of the preview tables (docs/12 M2).
#include <cmath>
#include <fstream>

#include "util/json.h"
#include "film/module_bake.h"
#include "film/tables.h"
#include "nlg_test.h"

using nlg::json::Value;

TEST(json_parses_nested_values) {
    Value v;
    std::string err;
    CHECK(nlg::json::parse(R"({"a": [1, 2.5, -3e2], "b": {"c": true, "d": null}, "e": "x\"yä"})", v, err));
    CHECK(v["a"].size() == 3);
    CHECK(v["a"][1].num() == 2.5 && v["a"][2].num() == -300.0);
    CHECK(v["b"]["c"].flag() && v["b"]["d"].is_null());
    CHECK(v["e"].str() == "x\"y\xc3\xa4");  // ä as UTF-8
    CHECK(v["missing"].is_null() && v["a"][9].is_null());
}

TEST(json_reports_errors) {
    Value v;
    std::string err;
    CHECK(!nlg::json::parse(R"({"a": [1, 2})", v, err));
    CHECK(!err.empty());
    CHECK(!nlg::json::parse("[1] x", v, err));
}

TEST(json_rejects_non_finite_numbers) {
    Value v;
    std::string err;
    for (const char* text : {"[inf]", "[-inf]", "[Infinity]", "[1e999]", "[-1e999]", "[0x10]", "[-nan]"})
        CHECK_MSG(!nlg::json::parse(text, v, err), text);
    // NaN literal (Python json) stays accepted as 0 as before
    CHECK_MSG(nlg::json::parse("[NaN, 1e300]", v, err), err);
    CHECK(v[0].num() == 0.0 && v[1].num() == 1e300);
}

TEST(json_surrogates_and_truncation) {
    Value v;
    std::string err;
    CHECK_MSG(nlg::json::parse(R"(["\ud83d\ude00"])", v, err), err);  // valid surrogate pair: U+1F600
    CHECK(v[0].str() == "\xf0\x9f\x98\x80");
    CHECK(!nlg::json::parse(R"(["\ud83d\u0041"])", v, err));  // broken pair (low one missing)
    CHECK(!nlg::json::parse(R"(["\ud83d"])", v, err));  // single high surrogate
    CHECK(!nlg::json::parse(R"(["\ud83dx"])", v, err));
    CHECK(!nlg::json::parse(R"(["\ude00"])", v, err));  // single low surrogate
    CHECK(!nlg::json::parse("{", v, err));  // truncated text
    CHECK(!nlg::json::parse(R"({"a":1,)", v, err));
    CHECK(!nlg::json::parse(R"({"a":)", v, err));
    CHECK(!nlg::json::parse(R"(["ab)", v, err));
    CHECK(nlg::json::parse(std::string(64, '[') + std::string(64, ']'), v, err));  // depth 64 works
    CHECK(!nlg::json::parse(std::string(70, '[') + std::string(70, ']'), v, err));  // deeper does not
    CHECK(!nlg::json::parse(std::string(100000, '['), v, err));  // no stack overflow
}

TEST(half_float_conversion) {
    using nlg::preview::half_to_float;
    CHECK(half_to_float(0x3C00) == 1.0f);
    CHECK(half_to_float(0xC000) == -2.0f);
    CHECK(half_to_float(0x7BFF) == 65504.0f);
    CHECK(std::fabs(half_to_float(0x0001) - 5.96046448e-8f) < 1e-12f);  // smallest subnormal number
}

TEST(push_values_interpolate) {
    nlg::preview::PreviewTables t;
    t.push_table = {{0, 0, 0, 0, 1, 1, 1, 0, 0, 0}, {1, 0.2f, 0.2f, 0.2f, 1.2f, 1.2f, 1.2f, 0.1f, 0.1f, 0.1f}};
    std::array<float, 3> s{}, g{}, f{};
    nlg::preview::push_values(t, 0.5f, s, g, f);
    CHECK(std::fabs(s[0] - 0.1f) < 1e-6f && std::fabs(g[1] - 1.1f) < 1e-6f && std::fabs(f[2] - 0.05f) < 1e-6f);
}

// Data from the lab: run_tests.sh exports warm400 (nlglab preview-export --parity) and copies it here.
static const char* kDataDir = "/data/local/tmp/nlg_data/warm400";

TEST(load_lab_export) {
    if (!std::ifstream(std::string(kDataDir) + "/manifest.json")) {
        ::nlg::test::skip(std::string(kDataDir) + " is missing");
        return;
    }
    nlg::preview::PreviewTables t;
    std::string err;
    CHECK_MSG(nlg::preview::load_from_directory(kDataDir, t, err), err);
    CHECK(t.kind == nlg::preview::OutputKind::Scan);
    CHECK((t.table("a_lut")->shape == std::vector<int>{3, 33, 33, 33, 4}));
    CHECK((t.table("b_lut")->shape == std::vector<int>{33, 33, 33, 4}));
    CHECK(t.table("d_curves")->shape[1] == 1024);
    CHECK(t.push_table.size() >= 2 && t.h_white > 0 && t.s_min > 0);
    CHECK(t.scan_gamma[1] > 0.1f && t.curve_k > 0);
    // Cell grain: characteristic values instead of grain bank, in the block modules (Plan 5b, task 1)
    const auto& g = t.modules[nlg::preview::kModule_grain];
    CHECK(g.selected && g.values[nlg::preview::kBaked_grain_n] > 0 && g.values[nlg::preview::kBaked_grain_layer_mass] > 0);
}

// Block "modules" of the manifest (bake result of the modules, module_bake.h): selected and values per bake.out. No
// module has a bake yet, hence its own bake table.
namespace {
constexpr nlg::preview::BakeOutInfo kTestOut[] = {{"angle_deg", 0, 1}, {"rgb", 1, 3}, {"soft", 4, 1}};
const nlg::preview::ModuleBakeInfo kTestBakes[] = {{nlg::preview::kModule_graduated, "graduated", "graduated",
                                                    nlg::preview::BakeSite::Exposure, nullptr, kTestOut, 3, nullptr, 0,
                                                    nullptr}};
const nlg::preview::ModuleBakeTable kTestTable{kTestBakes, 1};

bool read_block(const char* text, nlg::preview::PreviewTables& t, std::string& err) {
    Value v;
    CHECK_MSG(nlg::json::parse(text, v, err), err);
    return nlg::preview::read_modules_block(v, t, err, kTestTable);
}
}  // namespace

TEST(preview_tables_modules_block) {
    using nlg::preview::kModule_graduated;
    nlg::preview::PreviewTables t;
    std::string err;
    CHECK_MSG(read_block(R"({"graduated": {"selected": true, "values": {"angle_deg": 30.0, "rgb": [1, 2, 3], "soft": true}}})",
                         t, err),
              err);
    const auto& g = t.modules[kModule_graduated];
    CHECK(g.selected && (g.values == std::vector<float>{30.0f, 1.0f, 2.0f, 3.0f, 1.0f}));
    for (int k = 0; k < nlg::preview::kModuleCount; ++k)
        if (k != kModule_graduated) CHECK(!t.modules[size_t(k)].selected && t.modules[size_t(k)].values.empty());
    nlg::preview::PreviewTables u;
    CHECK_MSG(read_block(R"({"graduated": {"values": {"angle_deg": 5}}})", u, err), err);  // without selected: not selected
    CHECK(!u.modules[kModule_graduated].selected && u.modules[kModule_graduated].values.size() == 5);
    CHECK(!read_block(R"({"gibtsnicht": {"selected": true}})", u, err) && err.find("gibtsnicht") != std::string::npos);
    CHECK(!read_block(R"({"graduated": {"values": {"winkel": 1}}})", u, err) && err.find("winkel") != std::string::npos);
    CHECK(!read_block(R"({"graduated": {"values": {"rgb": [1, 2]}}})", u, err) && err.find("rgb") != std::string::npos);
    CHECK(!read_block(R"({"graduated": {"values": {"angle_deg": [1, 2]}}})", u, err) &&
          err.find("angle_deg") != std::string::npos);
    CHECK(!read_block(R"({"graduated": {"values": {"angle_deg": "x"}}})", u, err));
    // Entry or values that are not an object
    CHECK(!read_block(R"({"graduated": true})", u, err) && err.find("modules.graduated: not an object") != std::string::npos);
    CHECK(!read_block(R"({"graduated": [1]})", u, err) && err.find("modules.graduated: not an object") != std::string::npos);
    CHECK(!read_block(R"({"graduated": {"values": [1, 2]}})", u, err) &&
          err.find("modules.graduated.values: not an object") != std::string::npos);
    CHECK(!read_block(R"({"graduated": {"values": 3}})", u, err) &&
          err.find("modules.graduated.values: not an object") != std::string::npos);
    // Via load_from_memory with the generated table: an empty block works, an unknown module is an error
    std::string text;
    if (!nlg::preview::read_file(std::string(kDataDir) + "/manifest.json", text)) SKIP(std::string(kDataDir) + " is missing");
    std::map<std::string, std::string> files;
    Value m;
    CHECK_MSG(nlg::json::parse(text, m, err), err);
    for (const auto& [name, info] : m["tables"].object) {
        std::string bytes;
        CHECK(nlg::preview::read_file(std::string(kDataDir) + "/" + info["file"].str(), bytes));
        files[info["file"].str()] = std::move(bytes);
    }
    const size_t brace = text.find('{');
    auto with_block = [&](const std::string& block) {
        return text.substr(0, brace + 1) + "\"modules\": " + block + ", " + text.substr(brace + 1);
    };
    nlg::preview::PreviewTables a, b;
    CHECK_MSG(nlg::preview::load_from_memory(with_block("{}"), files, a, err), err);
    CHECK(!nlg::preview::load_from_memory(with_block(R"({"gibtsnicht": {"selected": true}})"), files, b, err) &&
          err.find("gibtsnicht") != std::string::npos);
    // FILM-08: a shape with the right byte count but the wrong rank (a_lut as 107811 × 4) is rejected;
    // FilmPass::create would index shape[2] and shape[3]
    std::string bad = text;
    const size_t at = bad.find("[", bad.find("\"shape\"", bad.find("\"a_lut\"")));
    bad.replace(at, bad.find("]", at) + 1 - at, "[107811, 4]");
    nlg::preview::PreviewTables c;
    CHECK(!nlg::preview::load_from_memory(bad, files, c, err) && err.find("a_lut") != std::string::npos);
    std::printf("    wrong shape: %s\n", err.c_str());
}

// Manifests with the keys of the creative blocks before Plan 3 (graduated, lightLeak, multiExposure, sabattier,
// dodgeBurn) are an error: the blocks are now in the block "modules". sceneOptics stays (input of
// scene_optics).
TEST(preview_tables_rejects_old_creative_keys) {
    std::string text, err;
    if (!nlg::preview::read_file(std::string(kDataDir) + "/manifest.json", text)) {
        ::nlg::test::skip(std::string(kDataDir) + " is missing");
        return;
    }
    Value m;
    CHECK_MSG(nlg::json::parse(text, m, err), err);
    std::map<std::string, std::string> files;
    for (const auto& [name, info] : m["tables"].object) {
        std::string bytes;
        CHECK(nlg::preview::read_file(std::string(kDataDir) + "/" + info["file"].str(), bytes));
        files[info["file"].str()] = std::move(bytes);
    }
    const size_t brace = text.find('{');
    auto with_key = [&](const std::string& entry) {
        return text.substr(0, brace + 1) + entry + ", " + text.substr(brace + 1);
    };
    // Add sceneOptics only if the manifest does not have the key yet (otherwise it would be in there twice).
    const std::string with_scene = m.find("sceneOptics") ? text : with_key(R"("sceneOptics": [])");
    nlg::preview::PreviewTables ok;
    CHECK_MSG(nlg::preview::load_from_memory(with_scene, files, ok, err), err);
    for (const char* key : {"graduated", "lightLeak", "multiExposure", "sabattier", "dodgeBurn"}) {
        nlg::preview::PreviewTables t;
        CHECK_MSG(!nlg::preview::load_from_memory(with_key("\"" + std::string(key) + "\": {}"), files, t, err), key);
        CHECK_MSG(err == std::string("Manifest: ") + key + ": stale manifest, rebake", err);
    }
}

// Film data of halation, adjacency effects and grain in the block "modules" (Plan 5b, task 1): the baked values lie from
// kBaked_<id>_<name> in values (generated bake table). Without an entry the module is not selected (film without the
// section).
TEST(preview_tables_film_data_in_module_channel) {
    namespace p = nlg::preview;
    Value block;
    std::string err;
    CHECK_MSG(nlg::json::parse(R"({
        "halation": {"selected": true, "values": {"amount": 1.5, "radius_um": 120, "strength": [0.02, 0.006, 0.0005]}},
        "adjacency": {"selected": true, "values": {"amount": [0.0, 0.12, 0.06], "radius_um": [55, 56, 57]}},
        "grain": {"selected": true, "values": {"strength": 2.0, "animate": 1, "monochrome": 0,
            "layer_dmax": [1, 2, 3, 4, 5, 6], "layer_mass": [0.1, 0.2, 0.3, 0.4, 0.5, 0.6], "n": 4, "clump_um": 10,
            "cloud_um": 3, "size_factor": 1.25, "split": [0.8, 0.3, 0.4], "reversal": 0, "shared": 1,
            "layer_share": 0.7}}})",
                               block, err),
              err);
    p::PreviewTables t;
    CHECK_MSG(p::read_modules_block(block, t, err), err);
    const auto& h = t.modules[p::kModule_halation];
    CHECK(h.selected && int(h.values.size()) == p::kBakedSize_halation);
    CHECK(h.values[p::kBaked_halation_amount] == 1.5f && h.values[p::kBaked_halation_radius_um] == 120.0f);
    CHECK(h.values[p::kBaked_halation_strength + 1] == 0.006f && h.values[p::kBaked_halation_strength + 2] == 0.0005f);
    const auto& a = t.modules[p::kModule_adjacency];
    CHECK(a.selected && a.values[p::kBaked_adjacency_amount + 1] == 0.12f &&
          a.values[p::kBaked_adjacency_radius_um + 2] == 57.0f);
    const auto& g = t.modules[p::kModule_grain];
    CHECK(g.selected && int(g.values.size()) == p::kBakedSize_grain && p::kBakedSize_grain == 25);
    CHECK(g.values[p::kBaked_grain_strength] == 2.0f && g.values[p::kBaked_grain_animate] == 1.0f);
    CHECK(g.values[p::kBaked_grain_layer_dmax + 5] == 6.0f && g.values[p::kBaked_grain_layer_mass + 3] == 0.4f);
    CHECK(g.values[p::kBaked_grain_size_factor] == 1.25f && g.values[p::kBaked_grain_split + 2] == 0.4f);
    CHECK(g.values[p::kBaked_grain_shared] == 1.0f && g.values[p::kBaked_grain_layer_share] == 0.7f);
    // without section: not selected, no values
    Value none;
    CHECK_MSG(nlg::json::parse(R"({"adjacency": {"selected": true, "values": {"amount": [1, 1, 1]}}})", none, err), err);
    p::PreviewTables u;
    CHECK_MSG(p::read_modules_block(none, u, err), err);
    CHECK(!u.modules[p::kModule_halation].selected && u.modules[p::kModule_halation].values.empty());
    CHECK(!u.modules[p::kModule_grain].selected && u.modules[p::kModule_grain].values.empty());
    CHECK(u.modules[p::kModule_adjacency].selected);
    // Lab export: halation, adjacency effects and grain of the film in the block modules
    p::PreviewTables w;
    if (!p::load_from_directory(kDataDir, w, err)) {
        ::nlg::test::skip(std::string(kDataDir) + " is missing");
        return;
    }
    for (int k : {p::kModule_halation, p::kModule_adjacency, p::kModule_grain})
        CHECK_MSG(w.modules[size_t(k)].selected, "warm400: module " + std::to_string(k) + " not selected");
}

// Manifests with the film keys before Plan 5b (halation, adjacency, grain at the top level) are an error like
// the creative blocks before Plan 3: the data are now in the block "modules".
TEST(preview_tables_rejects_old_film_keys) {
    std::string text, err;
    if (!nlg::preview::read_file(std::string(kDataDir) + "/manifest.json", text)) {
        ::nlg::test::skip(std::string(kDataDir) + " is missing");
        return;
    }
    Value m;
    CHECK_MSG(nlg::json::parse(text, m, err), err);
    std::map<std::string, std::string> files;
    for (const auto& [name, info] : m["tables"].object) {
        std::string bytes;
        CHECK(nlg::preview::read_file(std::string(kDataDir) + "/" + info["file"].str(), bytes));
        files[info["file"].str()] = std::move(bytes);
    }
    const size_t brace = text.find('{');
    for (const char* key : {"halation", "adjacency", "grain"}) {
        CHECK_MSG(!m.find(key), std::string("Lab export with old key ") + key);
        nlg::preview::PreviewTables t;
        const std::string old = text.substr(0, brace + 1) + "\"" + key + "\": {}, " + text.substr(brace + 1);
        CHECK_MSG(!nlg::preview::load_from_memory(old, files, t, err), key);
        CHECK_MSG(err == std::string("Manifest: ") + key + ": stale manifest, rebake", err);
    }
}
