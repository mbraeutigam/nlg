// Reference photos (Plan 5b, task 10; spec §6): real captures through the darkroom of the public C API
// (nlg_developer_*, nlg_darkroom_*), preview image with long side 1024, factory settings (settings = NULL).
// Inputs under /data/local/tmp/nlg_data/refphotos (run_tests.sh uploads them from $NLG_REFPHOTOS, not checked in):
//   ast.dng, kirche.dng   the two reference captures
//   pack/                 preset pack of the app (core/presets/src/main/assets/packs) of this revision
//   modules.txt           per line "<module> <block> <film> <output>": one recipe per selectable module (written by the final
//                         revision so that both revisions get the same block selection)
// Cases: every film of the pack with its default output on both photos, plus on Ast per line of modules.txt the
// block on the named film. With NLG_REFPHOTOS_RECORD=1 the test writes refphotos_out/<photo>_<film>[_<module>].bin
// (linear sRGB as float RGB, from the RGBA 8 bit result of the C API); otherwise it compares against the capture
// uploaded there: ΔE2000 mean ≤ 0.1, p95 ≤ 0.3. If an input or a capture is missing, it fails.
// The file does not depend on the revision: it also runs unchanged on the starting revision 76f8ee40.
#include <dirent.h>

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdlib>
#include <fstream>
#include <sstream>
#include <string>
#include <vector>

#include "color_util.h"
#include "nlg/nlg.h"
#include "nlg_test.h"

namespace {

const std::string kRefDir = "/data/local/tmp/nlg_data/refphotos";
const std::string kOutDir = "/data/local/tmp/nlg_data/refphotos_out";

struct ModuleCase {
    std::string module, variant, film, output;
};

// Short name of the output from the default output in the index ("nlg.scan.neutral" → "neutral")
std::string short_output(const std::string& id) {
    const size_t dot = id.rfind('.');
    return dot == std::string::npos ? id : id.substr(dot + 1);
}

// Films of the pack (folder films/*) with their default output from index.json, sorted by ID
bool pack_films(std::vector<std::pair<std::string, std::string>>& films, std::string& error) {
    nlg::json::Value index;
    if (!nlg::test::read_json(kRefDir + "/pack/index.json", index, error)) return false;
    DIR* d = opendir((kRefDir + "/pack/films").c_str());
    if (!d) return error = kRefDir + "/pack/films is missing", false;
    std::vector<std::string> ids;
    while (const dirent* e = readdir(d))
        if (e->d_name[0] != '.') ids.emplace_back(e->d_name);
    closedir(d);
    std::sort(ids.begin(), ids.end());
    for (const auto& id : ids) {
        std::string output;
        for (const auto& f : index["films"].array)
            if (f["id"].str() == id) output = short_output(f["defaultOutput"].str());
        if (output.empty()) return error = "Film " + id + " without defaultOutput in index.json", false;
        films.emplace_back(id, output);
    }
    if (films.empty()) return error = "no films in " + kRefDir + "/pack/films", false;
    return true;
}

bool read_module_cases(std::vector<ModuleCase>& cases, std::string& error) {
    std::ifstream f(kRefDir + "/modules.txt");
    if (!f) return error = kRefDir + "/modules.txt is missing", false;
    std::string line;
    while (std::getline(f, line)) {
        if (line.empty() || line[0] == '#') continue;
        std::istringstream s(line);
        ModuleCase c;
        if (!(s >> c.module >> c.variant >> c.film >> c.output))
            return error = "modules.txt: invalid line: " + line, false;
        cases.push_back(c);
    }
    if (cases.empty()) return error = "modules.txt without recipes", false;
    return true;
}

// sRGB 8 bit → linear
float srgb_to_linear(uint8_t v) {
    const float c = float(v) / 255.0f;
    return c <= 0.04045f ? c / 12.92f : std::pow((c + 0.055f) / 1.055f, 2.4f);
}

bool write_floats(const std::string& path, const std::vector<float>& v) {
    std::ofstream f(path, std::ios::binary);
    f.write(reinterpret_cast<const char*>(v.data()), static_cast<std::streamsize>(v.size() * sizeof(float)));
    return bool(f);
}

struct Stats {
    int cases = 0;
    double worst_mean = 0, worst_p95 = 0, worst_max = 0;
};

// Set the look, render with factory settings, record as linear float RGB or compare against the capture
void run_case(nlg_darkroom* dr, const std::string& name, const std::string& film, const std::string& output,
              const std::string& adjust, bool record, Stats& stats) {
    char msg[512] = {};
    nlg_look look = {};
    const std::string pack = kRefDir + "/pack";
    look.pack_dir = pack.c_str();
    look.film = film.c_str();
    look.output = output.c_str();
    look.adjust = adjust.empty() ? nullptr : adjust.c_str();
    if (nlg_darkroom_set_look(dr, &look, msg, sizeof msg) != NLG_OK) {
        CHECK_MSG(false, name + ": set_look: " + msg);
        return;
    }
    nlg_darkroom_info info = {};
    CHECK(nlg_darkroom_get_info(dr, &info) == NLG_OK);
    std::vector<uint8_t> rgba(size_t(info.width) * size_t(info.height) * 4);
    if (rgba.empty() || nlg_darkroom_render(dr, nullptr, rgba.data(), rgba.size(), msg, sizeof msg) != NLG_OK) {
        CHECK_MSG(false, name + ": render: " + msg);
        return;
    }
    std::vector<float> lin(size_t(info.width) * size_t(info.height) * 3);
    for (size_t i = 0; i < lin.size() / 3; ++i)
        for (int c = 0; c < 3; ++c) lin[i * 3 + c] = srgb_to_linear(rgba[i * 4 + c]);
    const std::string path = kOutDir + "/" + name + ".bin";
    ++stats.cases;
    if (record) {
        CHECK_MSG(write_floats(path, lin), path + " not written");
        std::printf("    %-44s recorded %d × %d\n", name.c_str(), info.width, info.height);
        return;
    }
    std::vector<float> ref;
    if (!nlg::test::read_floats(path, ref)) {
        CHECK_MSG(false, path + " is missing: first record with NLG_REFPHOTOS_RECORD=1 (lab/out/refphotos)");
        return;
    }
    if (ref.size() != lin.size()) {
        CHECK_MSG(false, name + ": size differs from the capture");
        return;
    }
    std::vector<double> de(lin.size() / 3);
    double mean = 0;
    for (size_t i = 0; i < de.size(); ++i) {
        double la[3], lb[3];
        nlg::test::to_lab(&ref[i * 3], la);
        nlg::test::to_lab(&lin[i * 3], lb);
        mean += de[i] = nlg::test::delta_e2000(la, lb);
    }
    mean /= double(de.size());
    std::sort(de.begin(), de.end());
    const double p95 = de[de.size() * 95 / 100], max = de.back();
    std::printf("    %-44s ΔE2000 mean %.3f  p95 %.3f  max %.3f\n", name.c_str(), mean, p95, max);
    stats.worst_mean = std::max(stats.worst_mean, mean);
    stats.worst_p95 = std::max(stats.worst_p95, p95);
    stats.worst_max = std::max(stats.worst_max, max);
    CHECK_MSG(mean <= 0.1 && p95 <= 0.3, name);
}

}  // namespace

TEST(reference_photos) {
    const char* rec = std::getenv("NLG_REFPHOTOS_RECORD");
    const bool record = rec && std::string(rec) == "1";
    std::string err;
    std::vector<std::pair<std::string, std::string>> films;
    std::vector<ModuleCase> modules;
    if (!pack_films(films, err) || !read_module_cases(modules, err)) {
        CHECK_MSG(false, err + " (set NLG_REFPHOTOS when calling run_tests.sh)");
        return;
    }
    if (!record) nlg::test::print_baseline(kOutDir + "/BASELINE.txt");
    const char* photos[] = {"ast", "kirche"};
    for (const char* photo : photos)
        if (!std::ifstream(kRefDir + "/" + photo + ".dng")) {
            CHECK_MSG(false, kRefDir + "/" + photo + ".dng is missing (set NLG_REFPHOTOS when calling run_tests.sh)");
            return;
        }
    char msg[512] = {};
    nlg_developer* dev = nullptr;
    if (nlg_developer_create(&dev, msg, sizeof msg) != NLG_OK) {
        CHECK_MSG(false, std::string("developer_create: ") + msg);
        return;
    }
    Stats stats;
    for (const char* photo : photos) {
        nlg_darkroom* dr = nullptr;
        const std::string dng = kRefDir + "/" + photo + ".dng";
        if (nlg_darkroom_open(dev, dng.c_str(), 1024, 0, 0.0, 0, 0.0, 0.0, 0.0, &dr, msg, sizeof msg) != NLG_OK) {
            CHECK_MSG(false, dng + ": darkroom_open: " + msg);
            continue;
        }
        for (const auto& [film, output] : films)
            run_case(dr, std::string(photo) + "_" + film, film, output, "", record, stats);
        if (std::string(photo) == "ast")
            for (const auto& m : modules)
                run_case(dr, std::string(photo) + "_" + m.film + "_" + m.module, m.film, m.output,
                         "{\"modules\": [\"" + m.variant + "\"]}", record, stats);
        nlg_darkroom_close(dr);
    }
    nlg_developer_destroy(dev);
    if (record)
        std::printf("    %d cases recorded (%zu films × 2 photos, %zu modules on Ast)\n", stats.cases, films.size(),
                    modules.size());
    else
        std::printf("    %d cases, worst case: ΔE2000 mean %.3f  p95 %.3f  max %.3f\n", stats.cases,
                    stats.worst_mean, stats.worst_p95, stats.worst_max);
}
