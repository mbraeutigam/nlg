// Golden images of the film chain (Plan 1 of the modular pipeline, task 1): starting state before the rebuild.
// With NLG_GOLDEN_RECORD=1 the test writes golden/<set>_<case>.bin per set and case (float RGB, like shader_*.bin);
// otherwise it compares against them: ΔE2000 mean ≤ 0.1, p95 ≤ 0.3. run_tests.sh uploads lab/out/golden or fetches the
// capture there.
// With NLG_GOLDEN_RECORD=new (Plan 2a, task 1) it writes only missing images and compares the existing ones as
// otherwise; this way new cases are added without changing the old images.
// Groups: per set from kSets the cases of the film chain, per creative set creative/creative_tiled (tables baked by the
// lab), per recipe case from kRecipeCases recipe2 (Pack::bake of the app, Plan 3 task 1) and per legacy file from
// core/media/src/test/resources/look_v1 look_files (resolved inputs from the snapshot, Plan 4a task 1).
// Provenance: run_tests.sh writes golden/BASELINE.txt (commit, device, date) on record; the test prints it. A failing
// golden case is a regression until proven otherwise: do not re-record to make it pass (docs/12 §6).
#include <dirent.h>

#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <functional>
#include <iterator>
#include <utility>

#include "film/film_pass.h"
#include "film/film_settings_convert.h"
#include "film/pack.h"
#include "util/json.h"
#include "color_util.h"
#include "nlg_test.h"
#include "test_sets.h"
#include "vk/context.h"

using nlg::test::delta_e2000;
using nlg::test::read_floats;
using nlg::test::to_lab;

namespace {

// Counts non-finite values (NaN, Inf) in an image
size_t count_nonfinite(const std::vector<float>& v) {
    size_t n = 0;
    for (float x : v) n += std::isfinite(x) ? 0 : 1;
    return n;
}

// ΔE2000 between two images (linear sRGB): mean and p95. Returns the number of non-finite values in both
// images; if it is > 0, nothing is computed (std::sort with NaN is undefined).
size_t golden_delta(const std::vector<float>& a, const std::vector<float>& b, double& mean, double& p95, double& max,
                    double* p999 = nullptr) {
    mean = p95 = max = 0;
    if (const size_t bad = count_nonfinite(a) + count_nonfinite(b)) return bad;
    std::vector<double> de(a.size() / 3);
    for (size_t i = 0; i < de.size(); ++i) {
        double la[3], lb[3];
        to_lab(&a[i * 3], la);
        to_lab(&b[i * 3], lb);
        de[i] = delta_e2000(la, lb);
    }
    for (double d : de) mean += d;
    mean /= double(de.size());
    std::sort(de.begin(), de.end());
    p95 = de[de.size() * 95 / 100];
    max = de.back();
    if (p999) *p999 = de[de.size() * 999 / 1000];
    return 0;
}

bool write_floats(const std::string& path, const std::vector<float>& v) {
    std::ofstream f(path, std::ios::binary);
    f.write(reinterpret_cast<const char*>(v.data()), static_cast<std::streamsize>(v.size() * sizeof(float)));
    return bool(f);
}

// Largest deviation per channel (linear) between two images: effect of a case relative to its reference
double max_abs_diff(const std::vector<float>& a, const std::vector<float>& b) {
    double worst = 0.0;
    for (size_t i = 0; i < a.size() && i < b.size(); ++i) worst = std::max(worst, double(std::fabs(a[i] - b[i])));
    return worst;
}

// Local errors (docs/49 TST-04): the golden images come from the same device and code, so ΔE is about 0 everywhere.
// Not 1.5 × the measurement: on 2026-12-10 the images were older than the commits of 2026-12-09 (keep_light, bloom),
// and cases with bloom or optics showed p99.9 up to 10.7 and max up to 30.8 with mean and p95 still inside.
constexpr double kGoldenP999 = 1.0, kGoldenMax = 5.0;

enum class RecordMode { compare, all, missing };  // without variable, NLG_GOLDEN_RECORD=1, NLG_GOLDEN_RECORD=new

struct GoldenCase {
    const char* name;
    nlg::preview::FilmSettings s;
    const std::vector<float>* in;
    int tile_rows;    // 0 = whole image
    const char* ref;  // strips: case they must equal; otherwise reference for the effect (nullptr = none)
};

// Draw the cases of a set in order and, depending on the mode, record them or compare them with the golden images.
// extra: further exposures (multiple exposure) as in check_parity. References must come before their case.
// results: if set, it receives the drawn images per case (for comparisons outside the call).
using CaseResults = std::vector<std::pair<std::string, std::vector<float>>>;
void run_cases(const nlg::vk::Context& ctx, nlg::preview::FilmPass& pass, const std::string& set,
               const GoldenCase* cases, size_t count, const std::vector<std::vector<float>>& extra, int w, int h,
               RecordMode mode, const std::string& golden_dir, CaseResults* results = nullptr) {
    std::string err;
    CaseResults done;  // results per case, for strips and effect
    auto result_of = [&](const char* name) -> const std::vector<float>* {
        for (const auto& [n, v] : done)
            if (n == name) return &v;
        return nullptr;
    };
    for (size_t k = 0; k < count; ++k) {
        const GoldenCase& gc = cases[k];
        pass.update(gc.s);
        std::vector<float> out;
        int tiles = 0;
        {
            nlg::preview::OffscreenRenderer r(ctx, pass);
            if (gc.tile_rows > 0) r.set_tile_rows(gc.tile_rows);
            CHECK_MSG(r.set_input(*gc.in, w, h, err), err);
            for (const auto& e : extra) CHECK_MSG(r.add_exposure(e, w, h, err), err);
            CHECK_MSG(r.render(out, err), err);
            tiles = r.tile_count();
        }
        CHECK(out.size() == size_t(w) * h * 3);
        const std::string label = set + "_" + gc.name;
        const std::vector<float>* ref = gc.ref ? result_of(gc.ref) : nullptr;
        if (gc.tile_rows > 0) {  // strips equal the whole image (tolerance as in the strip test)
            CHECK_MSG(ref != nullptr, label + ": reference is missing");
            if (ref) {
                const size_t bad = count_nonfinite(out) + count_nonfinite(*ref);
                double worst = 0.0;
                for (size_t i = 0; i < out.size() && i < ref->size(); ++i)
                    worst = std::max(worst, double(std::fabs(out[i] - (*ref)[i])) /
                                                std::max(0.05, double(std::fabs((*ref)[i]))));
                std::printf("    %-46s %d strips, max. deviation from %s %.2e\n", label.c_str(), tiles, gc.ref,
                            worst);
                CHECK_MSG(bad == 0, label + ": " + std::to_string(bad) + " non-finite values");
                CHECK_MSG(tiles >= 6, label + ": no strips");
                CHECK_MSG(out.size() == ref->size() && worst <= 2e-3, label + ": strips differ");
            }
        }
        const std::string path = golden_dir + label + ".bin";
        if (mode == RecordMode::all || (mode == RecordMode::missing && !std::ifstream(path))) {
            const size_t bad = count_nonfinite(out);
            CHECK_MSG(bad == 0, label + ": " + std::to_string(bad) + " non-finite values");
            CHECK_MSG(write_floats(path, out), path + " not written");
            if (mode == RecordMode::missing && gc.tile_rows == 0 && ref)
                std::printf("    %-46s recorded, effect vs. %s %.3e\n", label.c_str(), gc.ref, max_abs_diff(out, *ref));
            else
                std::printf("    %-46s aufgenommen\n", label.c_str());
        } else {
            std::vector<float> golden;
            if (!read_floats(path, golden) || golden.size() != out.size()) {
                CHECK_MSG(false, path + " is missing or has the wrong size");
            } else {
                double mean = 0, p95 = 0, max = 0, p999 = 0;
                const size_t bad = golden_delta(golden, out, mean, p95, max, &p999);
                CHECK_MSG(bad == 0, label + ": " + std::to_string(bad) + " non-finite values");
                if (gc.tile_rows == 0 && ref)
                    std::printf("    %-46s ΔE2000 mean %.3f  p95 %.3f  p99.9 %.3f  max %.3f  effect %.3e\n",
                                label.c_str(), mean, p95, p999, max, max_abs_diff(out, *ref));
                else
                    std::printf("    %-46s ΔE2000 mean %.3f  p95 %.3f  p99.9 %.3f  max %.3f\n", label.c_str(), mean, p95,
                                p999, max);
                CHECK_MSG(bad == 0 && mean <= 0.1 && p95 <= 0.3, label);
                // Local errors (docs/49 TST-04): same device, same code gives ΔE 0 almost everywhere
                CHECK_MSG(p999 <= kGoldenP999 && max <= kGoldenMax, label + ": local error (p99.9 or max)");
            }
        }
        done.emplace_back(gc.name, std::move(out));
    }
    if (results) *results = std::move(done);
}

// Reads parity.json, input and further exposures of a set under pack_ref (as in check_parity)
bool read_pack_ref_input(const std::string& dir, int& w, int& h, std::vector<float>& input,
                         std::vector<std::vector<float>>& extra, std::string& err) {
    nlg::json::Value info;
    if (!nlg::test::read_json(dir + "/parity/parity.json", info, err)) return false;
    h = static_cast<int>(info["shape"][0].num());
    w = static_cast<int>(info["shape"][1].num());
    if (!read_floats(dir + "/parity/input.bin", input) || input.size() != size_t(w) * h * 3) {
        err = dir + "/parity/input.bin is missing or has the wrong size";
        return false;
    }
    extra.clear();
    if (const auto* ex = info.find("exposures"))
        for (const auto& e : ex->array) {
            extra.emplace_back();
            if (!read_floats(dir + "/parity/" + e.str(), extra.back())) {
                err = dir + "/parity/" + e.str() + " is missing";
                return false;
            }
        }
    return true;
}

// JSON text of a value (for parse_adjust): numbers with 17 digits, so without rounding.
std::string json_text(const nlg::json::Value& v) {
    using T = nlg::json::Value::Type;
    auto quote = [](const std::string& t) {
        std::string q = "\"";
        for (char c : t) {
            if (c == '"' || c == '\\') q += '\\';
            q += c;
        }
        return q + "\"";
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
            std::string t = "[";
            for (size_t i = 0; i < v.array.size(); ++i) t += (i ? ", " : "") + json_text(v.array[i]);
            return t + "]";
        }
        case T::Object: {
            std::string t = "{";
            for (size_t i = 0; i < v.object.size(); ++i)
                t += (i ? ", " : "") + quote(v.object[i].first) + ": " + json_text(v.object[i].second);
            return t + "}";
        }
    }
    return "null";
}

// Draw an image without a golden comparison (effect of the order in look_files)
bool render_once(const nlg::vk::Context& ctx, nlg::preview::FilmPass& pass, const nlg::preview::FilmSettings& s,
                 const std::vector<float>& input, const std::vector<std::vector<float>>& extra, int w, int h,
                 std::vector<float>& out, std::string& err) {
    pass.update(s);
    nlg::preview::OffscreenRenderer r(ctx, pass);
    if (!r.set_input(input, w, h, err)) return false;
    for (const auto& e : extra)
        if (!r.add_exposure(e, w, h, err)) return false;
    return r.render(out, err);
}

// Resolved engine inputs of a legacy file (look_v1/<name>.resolved.json, LookV1GoldenTest in core/media): film,
// output, light (null = daylight 5503 K), filters, aging, cross, engineAdjust and the controls (null =
// factory settings from pass.defaults(); missing controls likewise).
struct LookFile {
    std::string film, output;
    double cct = 5503.0;
    nlg::preview::BakeOptions options;
    nlg::json::Value info;
    const nlg::json::Value* settings = nullptr;  // points into info
};

bool read_look_file(const std::string& path, LookFile& lf, std::string& err) {
    if (!nlg::test::read_json(path, lf.info, err)) return false;
    const nlg::json::Value& v = lf.info;
    lf.film = v["film"].str();
    lf.output = v["output"].str();
    if (v["cctK"].is_number()) lf.cct = v["cctK"].number;
    for (const auto& f : v["filters"].array) lf.options.filters.push_back(f.str());
    lf.options.aging = v["aging"].str();
    lf.options.cross = v["cross"].flag();
    if (const auto* a = v.find("engineAdjust"); a && a->is_object())
        if (!nlg::preview::parse_adjust(json_text(*a), lf.options, err)) return false;
    lf.settings = v.find("settings");
    if (lf.settings && lf.settings->is_null()) lf.settings = nullptr;
    // Fewer controls than the engine knows are allowed (snapshot from before a new module): missing ones keep
    // their default from pass.defaults(), unknown names are rejected by apply_look_settings
    if (lf.settings && lf.settings->object.size() > size_t(nlg::core::kFilmSettingCount))
        return err = path + ": " + std::to_string(lf.settings->object.size()) + " controls", false;
    // Lower bound: only controls without legacy (name with a dot) may be missing, every old name must be in the snapshot
    if (lf.settings)
        for (const std::string_view name : nlg::core::kFilmSettingNames)
            if (name.find('.') == std::string_view::npos && !lf.settings->find(name))
                return err = path + ": control " + std::string(name) + " is missing", false;
    return true;
}

// Set controls from the snapshot by name; the snapshot names the controls like Kotlin (column Name of the
// field table), set_setting takes the qualified name of the same row
bool apply_look_settings(const nlg::json::Value& settings, nlg::preview::FilmSettings& s, std::string& err) {
    for (const auto& [name, val] : settings.object) {
        int i = 0;
        while (i < nlg::core::kFilmSettingCount && nlg::core::kFilmSettingNames[i] != name) ++i;
        if (i == nlg::core::kFilmSettingCount || !val.is_number()) return err = "Control " + name + " unknown", false;
        nlg::core::set_setting(s, nlg::core::kFilmSettingQualified[i], static_cast<float>(val.number));
    }
    return true;
}

// Names of the snapshots under dir (without .resolved.json), sorted
std::vector<std::string> list_look_files(const std::string& dir) {
    std::vector<std::string> names;
    const std::string suffix = ".resolved.json";
    if (DIR* d = opendir(dir.c_str())) {
        while (dirent* e = readdir(d)) {
            const std::string n = e->d_name;
            if (n.size() > suffix.size() && n.compare(n.size() - suffix.size(), suffix.size(), suffix) == 0)
                names.push_back(n.substr(0, n.size() - suffix.size()));
        }
        closedir(d);
    }
    std::sort(names.begin(), names.end());
    return names;
}

// Setup shared by the golden tests: mode from NLG_GOLDEN_RECORD, storage on the device, provenance, Vulkan context.
// The tests are split per group (docs/49 TST-13) so that a failure names the group and a single group can run alone;
// the filter golden_pipeline still selects all of them.
struct GoldenRun {
    RecordMode mode = RecordMode::compare;
    std::string dir = std::string(kRoot) + "golden/";
    nlg::vk::Context ctx;
    bool ok = false;

    GoldenRun() {
        const char* rec_env = std::getenv("NLG_GOLDEN_RECORD");
        if (rec_env && std::strcmp(rec_env, "1") == 0) mode = RecordMode::all;
        if (rec_env && std::strcmp(rec_env, "new") == 0) mode = RecordMode::missing;
        if (mode == RecordMode::compare && !std::ifstream(dir + "warm400_defaults.bin")) {
            CHECK_MSG(false, "Golden images are missing on the device (" + dir +
                                 "): first record with NLG_GOLDEN_RECORD=1, locally under lab/out/golden");
            return;
        }
        if (mode != RecordMode::all) nlg::test::print_baseline(dir + "BASELINE.txt");
        std::printf("    %s\n", mode == RecordMode::all       ? "Recording the golden images"
                               : mode == RecordMode::missing ? "Recording missing golden images, comparing the rest"
                                                             : "Comparison with the golden images");
        std::string err;
        ok = nlg::vk::create_context(ctx, err, {true});
        CHECK_MSG(ok, err);
    }
    ~GoldenRun() {
        if (ok) nlg::vk::destroy_context(ctx);
    }
    GoldenRun(const GoldenRun&) = delete;
    GoldenRun& operator=(const GoldenRun&) = delete;
};

// The 18 cases of the film chain for one set from kSets
void golden_core(const char* set) {
    GoldenRun g;
    if (!g.ok) return;
    std::string err;
    const std::string dir = std::string(kRoot) + set;
    nlg::json::Value info;
    if (!nlg::test::read_json(dir + "/parity/parity.json", info, err)) {
        CHECK_MSG(false, std::string(set) + ": " + err);
        return;
    }
    const int h = static_cast<int>(info["shape"][0].num()), w = static_cast<int>(info["shape"][1].num());
    std::vector<float> input, lamp;
    CHECK(read_floats(dir + "/parity/input.bin", input));
    CHECK(input.size() == size_t(w) * h * 3);
    // The halation explicitly gets the lamp as input (if present), otherwise the color chart
    const std::vector<float>* halo_input = &input;
    if (read_floats(dir + "/parity/input_lamp.bin", lamp)) {
        CHECK(lamp.size() == size_t(w) * h * 3);
        halo_input = &lamp;
    }
    nlg::preview::PreviewTables tables;
    CHECK_MSG(nlg::preview::load_from_directory(dir, tables, err), err);
    nlg::preview::FilmPass pass(g.ctx);
    CHECK_MSG(pass.create(tables, err), err);

    const nlg::preview::FilmSettings base = [&] {
        nlg::preview::FilmSettings s = pass.defaults();
        s.grain = 0.0f;  // grain is random
        return s;
    }();
    auto vignette = [](nlg::preview::FilmSettings& s) {
        s.vignette_ev = -1.5f;
        s.vignette_shape = 0.7f;
        s.frame_w = 0.8f;
        s.frame_h = 1.0f;
    };
    nlg::preview::FilmSettings all_on = base;
    vignette(all_on);
    all_on.halation = 1.0f;
    all_on.adjacency = 1.0f;
    all_on.lateral_ca = 20.0f;  // like the parity case lateral_ca (clearly visible)
    all_on.bloom = 0.5f;
    // Split toning like the parity case split_toning (lab preview-export --parity)
    all_on.split_shadow_hue = 220.0f;
    all_on.split_shadow = 0.8f;
    all_on.split_high_hue = 45.0f;
    all_on.split_high = 0.6f;
    all_on.split_balance = 0.5f;

    // Cases from Plan 2a, task 1: one per moving effect, all based on base
    auto lens_fx = [](nlg::preview::FilmSettings& s) {  // color fringing on highlights and register offset
        s.fringe = 0.8f;
        s.fringe_width_um = 30.0f;
        s.fringe_threshold_ev = 2.0f;
        s.misreg_r_x_um = 8.0f;
        s.misreg_b_y_um = -6.0f;
    };
    auto crossover = [](nlg::preview::FilmSettings& s) {  // Farbkippung
        s.cross_shadow = 0.7f;
        s.cross_shadow_hue = 120.0f;
        s.cross_high = 0.6f;
        s.cross_high_hue = 300.0f;
    };
    auto aging = [](nlg::preview::FilmSettings& s) {  // fading in light, yellowing, paper texture
        s.fade = 0.6f;
        s.fade_light = 1.0f;
        s.yellowing = 0.5f;
        s.paper_texture = 0.8f;
        s.texture_um = 80.0f;
    };
    auto dust = [](nlg::preview::FilmSettings& s) {  // dust and scratches
        s.dust = 0.8f;
        s.dust_um = 40.0f;
        s.scratches = 0.7f;
    };
    auto print = [](nlg::preview::FilmSettings& s) {  // highlights and matte
        s.highlights = 2.0f;
        s.matte = 0.5f;
    };
    nlg::preview::FilmSettings vig = base, halo = base;
    vignette(vig);
    halo.halation = 1.0f;
    nlg::preview::FilmSettings s_lens = base, s_fringe = base, s_cross = base, s_aging = base, s_dust = base,
                               s_print = base, s_grain = base, s_half = base, s_boost = base, s_vf = base,
                               s_bloom = base, s_all = all_on;
    lens_fx(s_lens);
    s_fringe.fringe = 1.0f;
    s_fringe.fringe_mode = 1.0f;  // at all hard edges
    crossover(s_cross);
    aging(s_aging);
    dust(s_dust);
    print(s_print);
    s_grain.grain = 1.0f;
    s_grain.frame = 0;  // fixed grain pattern
    s_half.strength = 0.5f;  // strength < 1: neutral_color with hooks
    vignette(s_half);
    s_half.lateral_ca = 20.0f;
    s_boost.strength = 1.6f;
    s_vf.camera_input = true;  // viewfinder path: camera input with approximation of the lateral CA
    s_vf.lateral_ca = 20.0f;
    s_bloom.bloom = 0.8f;
    s_bloom.bloom_highlights = 0.3f;
    s_bloom.bloom_tint = 0.6f;
    s_bloom.bloom_tint_hue = 30.0f;
    s_bloom.bloom_neutral = 0.4f;
    lens_fx(s_all);  // everything: all_on with all new effects except grain
    crossover(s_all);
    aging(s_all);
    dust(s_all);
    print(s_all);
    const GoldenCase cases[] = {
        {"defaults", base, &input, 0, nullptr},
        {"vignette", vig, &input, 0, "defaults"},
        {"halation", halo, halo_input, 0, nullptr},  // own input: no reference
        {"all_on", all_on, &input, 0, "defaults"},
        {"tiled", all_on, &input, 40, "all_on"},  // strip height like film_shader_tiles_equal_whole
        {"lens_fx", s_lens, &input, 0, "defaults"},
        {"fringe_edges", s_fringe, &input, 0, "defaults"},
        {"crossover", s_cross, &input, 0, "defaults"},
        {"aging", s_aging, &input, 0, "defaults"},
        {"dust", s_dust, &input, 0, "defaults"},
        {"print", s_print, &input, 0, "defaults"},
        {"grain", s_grain, &input, 0, "defaults"},
        {"strength_half", s_half, &input, 0, "defaults"},
        {"strength_boost", s_boost, &input, 0, "defaults"},
        {"viewfinder_ca", s_vf, &input, 0, "defaults"},
        {"bloom_tint", s_bloom, &input, 0, "defaults"},
        {"everything", s_all, &input, 0, "defaults"},
        {"everything_tiled", s_all, &input, 40, "everything"},
    };
    run_cases(g.ctx, pass, set, cases, std::size(cases), {}, w, h, g.mode, g.dir);
}

}  // namespace

TEST(golden_pipeline_core_warm400) { golden_core("warm400"); }
TEST(golden_pipeline_core_cinemanight400) { golden_core("cinemanight400"); }
TEST(golden_pipeline_core_teal100) { golden_core("teal100"); }
TEST(golden_pipeline_core_bwneutral400_baryt) { golden_core("bwneutral400_baryt"); }
TEST(golden_pipeline_core_standard) { golden_core("standard"); }

TEST(golden_pipeline_core_covers_sets) {  // a set added to kSets needs its own test above
    const char* covered[] = {"warm400", "cinemanight400", "teal100", "bwneutral400_baryt", "standard"};
    CHECK(std::size(kSets) == std::size(covered));
    for (size_t i = 0; i < std::min(std::size(kSets), std::size(covered)); ++i)
        CHECK_MSG(std::strcmp(kSets[i], covered[i]) == 0, std::string(kSets[i]) + " has no golden_pipeline_core test");
}

TEST(golden_pipeline_creative) {
    GoldenRun g;
    if (!g.ok) return;
    std::string err;
    // Creative blocks from the pack (Plan 2a, task 1): factory settings with block, whole and in strips
    for (const char* name : kCreativeSets) {
        const std::string dir = std::string(kRoot) + "pack_ref/" + name;
        nlg::json::Value info;
        if (!nlg::test::read_json(dir + "/parity/parity.json", info, err)) {
            CHECK_MSG(false, std::string(name) + ": " + err);
            continue;
        }
        const int h = static_cast<int>(info["shape"][0].num()), w = static_cast<int>(info["shape"][1].num());
        std::vector<float> input;
        CHECK(read_floats(dir + "/parity/input.bin", input));
        CHECK(input.size() == size_t(w) * h * 3);
        std::vector<std::vector<float>> extra;  // further exposures as in check_parity
        if (const auto* ex = info.find("exposures"))
            for (const auto& e : ex->array) {
                extra.emplace_back();
                CHECK(read_floats(dir + "/parity/" + e.str(), extra.back()));
            }
        nlg::preview::PreviewTables tables;
        CHECK_MSG(nlg::preview::load_from_directory(dir, tables, err), err);
        nlg::preview::FilmPass pass(g.ctx);
        CHECK_MSG(pass.create(tables, err), err);
        nlg::preview::FilmSettings s = pass.defaults();
        s.grain = 0.0f;  // grain is random
        const GoldenCase cases[] = {
            {"creative", s, &input, 0, nullptr},  // without a block there is no reference
            {"creative_tiled", s, &input, 40, "creative"},
        };
        run_cases(g.ctx, pass, name, cases, std::size(cases), extra, w, h, g.mode, g.dir);
    }
}

TEST(golden_pipeline_recipe2) {
    GoldenRun g;
    if (!g.ok) return;
    std::string err;
    // Recipes /2 via the app's C++ baking (Plan 3, task 1): Pack::bake from the lab packs instead of the tables baked by
    // the lab. For the 22 creative sets the deviation from the image of the group creative is also
    // printed (for information only). It comes from the factory control defaults (setting_defaults, e.g. lateralCa,
    // bloom) that Pack::bake sets and the lab manifest does not know; the peaks up to ΔE ~36 at edges and highlights
    // also come from the lateral CA and the bloom. Without these defaults both images are equal (ΔE 0.000).
    // The actual check of the baking (C++ against lab) is pack_bake_*_matches_lab in test_pack.cpp; recipe2
    // records the image that the app bakes from a recipe.
    nlg::preview::Pack pack;
    const bool pack_ok = pack.open(std::string(kRoot) + "packs", err);
    CHECK_MSG(pack_ok, err);
    for (const RecipeCase& rc : kRecipeCases) {
        if (!pack_ok) break;
        const std::string label = std::string(rc.name) + "_recipe2";
        int w = 0, h = 0;
        std::vector<float> input;
        std::vector<std::vector<float>> extra;
        if (!read_pack_ref_input(std::string(kRoot) + "pack_ref/" + rc.input_set, w, h, input, extra, err)) {
            CHECK_MSG(false, label + ": " + err);
            continue;
        }
        nlg::preview::BakeOptions options;
        if (!nlg::preview::parse_adjust(rc.adjust, options, err)) {
            CHECK_MSG(false, label + ": " + err);
            continue;
        }
        nlg::preview::PreviewTables tables;
        if (!pack.bake(rc.film, rc.output, rc.cct, tables, err, options)) {
            CHECK_MSG(false, label + ": " + err);
            continue;
        }
        nlg::preview::FilmPass pass(g.ctx);
        CHECK_MSG(pass.create(tables, err), err);
        nlg::preview::FilmSettings s = pass.defaults();
        s.grain = 0.0f;  // grain is random
        const GoldenCase cases[] = {{"recipe2", s, &input, 0, nullptr}};
        CaseResults results;
        run_cases(g.ctx, pass, rc.name, cases, std::size(cases), extra, w, h, g.mode, g.dir, &results);
        const bool creative = std::find_if(std::begin(kCreativeSets), std::end(kCreativeSets), [&](const char* n) {
                                  return std::strcmp(n, rc.name) == 0;
                              }) != std::end(kCreativeSets);
        std::vector<float> lab_baked;
        if (creative && !results.empty() && read_floats(g.dir + rc.name + "_creative.bin", lab_baked) &&
            lab_baked.size() == results.front().second.size()) {
            double mean = 0, p95 = 0, max = 0;
            golden_delta(lab_baked, results.front().second, mean, p95, max);
            std::printf("    %-46s to %s_creative (lab baking): ΔE2000 mean %.3f  p95 %.3f  max %.3f\n",
                        label.c_str(), rc.name, mean, p95, max);
        }
    }
}

TEST(golden_pipeline_look_files) {
    GoldenRun g;
    if (!g.ok) return;
    std::string err;
    nlg::preview::Pack pack;
    const bool pack_ok = pack.open(std::string(kRoot) + "packs", err);
    CHECK_MSG(pack_ok, err);
    // Legacy files before recipe format /3 (Plan 4a, task 1): per snapshot of the resolved inputs one image via
    // Pack::bake, all on the input of warm400_verlauf. recipe_future_minor has the same inputs as
    // recipe_modules_two and no image of its own. For recipe_optics_order the reverse order of the blocks must
    // yield a different image; for recipe_modules_two the effect is only printed.
    {
        const std::string look_dir = std::string(kRoot) + "look_v1/";
        const std::vector<std::string> names = list_look_files(look_dir);
        CHECK_MSG(names.size() == 24, "look_v1: " + std::to_string(names.size()) + " snapshots instead of 24");
        int w = 0, h = 0;
        std::vector<float> input;
        std::vector<std::vector<float>> extra;
        const bool input_ok =
            read_pack_ref_input(std::string(kRoot) + "pack_ref/warm400_verlauf", w, h, input, extra, err);
        CHECK_MSG(input_ok, err);
        for (const std::string& name : names) {
            if (!pack_ok || !input_ok) break;
            if (name == "recipe_future_minor") continue;
            const std::string label = name + "_look_files";
            LookFile lf;
            if (!read_look_file(look_dir + name + ".resolved.json", lf, err)) {
                CHECK_MSG(false, label + ": " + err);
                continue;
            }
            nlg::preview::PreviewTables tables;
            if (!pack.bake(lf.film, lf.output, lf.cct, tables, err, lf.options)) {
                CHECK_MSG(false, label + ": " + err);
                continue;
            }
            nlg::preview::FilmPass pass(g.ctx);
            CHECK_MSG(pass.create(tables, err), err);
            nlg::preview::FilmSettings s = pass.defaults();
            if (lf.settings && !apply_look_settings(*lf.settings, s, err)) {
                CHECK_MSG(false, label + ": " + err);
                continue;
            }
            s.grain = 0.0f;  // grain is random
            const GoldenCase cases[] = {{"look_files", s, &input, 0, nullptr}};
            CaseResults results;
            run_cases(g.ctx, pass, name, cases, std::size(cases), extra, w, h, g.mode, g.dir, &results);
            // Reverse order of the blocks: required for recipe_optics_order, only reported for recipe_modules_two
            // (graduated filter and light leak)
            const bool order_required = name == "recipe_optics_order";
            if ((order_required || name == "recipe_modules_two") && !results.empty()) {
                nlg::preview::BakeOptions reversed = lf.options;
                std::reverse(reversed.modules.begin(), reversed.modules.end());
                nlg::preview::PreviewTables rt;
                CHECK_MSG(pack.bake(lf.film, lf.output, lf.cct, rt, err, reversed), err);
                nlg::preview::FilmPass rpass(g.ctx);
                CHECK_MSG(rpass.create(rt, err), err);
                std::vector<float> out;
                CHECK_MSG(render_once(g.ctx, rpass, s, input, extra, w, h, out, err), err);
                const double effect = max_abs_diff(out, results.front().second);
                std::printf("    %-46s reverse order: effect %.3e%s\n", label.c_str(), effect,
                            effect > 1e-3 ? "" : " (no effect)");
                if (order_required) CHECK_MSG(effect > 1e-3, label + ": order of the blocks has no effect");
            }
        }
    }
}
