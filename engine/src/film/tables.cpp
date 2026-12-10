#include "film/tables.h"

#include <cstring>
#include <fstream>
#include <sstream>

#include "film/module_bake.h"
#include "util/json.h"

namespace nlg::preview {

bool read_file(const std::string& path, std::string& out) {
    std::ifstream f(path, std::ios::binary | std::ios::ate);
    if (!f) return false;
    if (f.tellg() > std::streamoff(512ll << 20)) return false;  // pack files are a few MB; refuse before reading
    f.seekg(0);
    std::ostringstream ss;
    ss << f.rdbuf();
    out = ss.str();
    return true;
}

namespace {

constexpr int kFormatVersion = 1;

template <size_t N>
void fill(std::array<float, N>& dst, const json::Value& v) {
    const auto nums = v.numbers();
    for (size_t i = 0; i < N && i < nums.size(); ++i) dst[i] = static_cast<float>(nums[i]);
}

void fill_ranges(std::array<std::array<float, 2>, 3>& dst, const json::Value& v) {
    for (size_t i = 0; i < 3; ++i) fill(dst[i], v[i]);
}

}  // namespace

size_t Table::count() const {
    size_t n = 1;
    for (int s : shape) n *= static_cast<size_t>(s);
    return shape.empty() ? 0 : n;
}

const Table* PreviewTables::table(const std::string& name) const {
    auto it = tables.find(name);
    return it == tables.end() ? nullptr : &it->second;
}

float half_to_float(uint16_t h) {
    const uint32_t sign = (h & 0x8000u) << 16;
    uint32_t exp = (h >> 10) & 0x1Fu;
    uint32_t mant = h & 0x3FFu;
    uint32_t bits;
    if (exp == 0) {
        if (mant == 0) {
            bits = sign;
        } else {  // subnormal
            exp = 127 - 15 + 1;
            while (!(mant & 0x400u)) { mant <<= 1; --exp; }
            mant &= 0x3FFu;
            bits = sign | (exp << 23) | (mant << 13);
        }
    } else if (exp == 31) {
        bits = sign | 0x7F800000u | (mant << 13);
    } else {
        bits = sign | ((exp + 127 - 15) << 23) | (mant << 13);
    }
    float f;
    std::memcpy(&f, &bits, sizeof f);
    return f;
}

bool load_from_memory(const std::string& manifest_text, const std::map<std::string, std::string>& files,
                      PreviewTables& out, std::string& error) {
    json::Value m;
    if (!json::parse(manifest_text, m, error)) {
        error = "Manifest: " + error;
        return false;
    }
    out = PreviewTables{};
    out.format_version = static_cast<int>(m["formatVersion"].num());
    if (out.format_version != kFormatVersion) {
        error = "Manifest: format version " + std::to_string(out.format_version) + " instead of " + std::to_string(kFormatVersion);
        return false;
    }
    out.film = m["presets"]["film"].str();
    out.output = m["presets"]["output"].str();
    out.status = m["status"].str();
    const auto& geo = m["geometry"];
    out.width_px = static_cast<int>(geo["widthPx"].num());
    out.height_px = static_cast<int>(geo["heightPx"].num());
    out.um_per_px = static_cast<float>(geo["umPerPx"].num());

    const auto& ex = m["exposure"];
    for (size_t r = 0; r < 3; ++r)
        for (size_t c = 0; c < 3; ++c) out.scene_to_model_rgb[r * 3 + c] = static_cast<float>(ex["sceneToModelRgb"][r][c].num());
    out.s_min = static_cast<float>(ex["sMin"].num());
    out.layer_weights.clear();
    if (const auto* lw = ex.find("layerWeights"))  // lateral CA (docs/33 §3.1)
        for (const auto& row : lw->array)
            for (const auto& v : row.array) out.layer_weights.push_back(static_cast<float>(v.num()));
    out.h_white = static_cast<float>(ex["hWhite"].num(1.0));

    if (const auto* rc = m.find("reciprocity")) {
        out.has_reciprocity = true;
        out.recip_amount = static_cast<float>((*rc)["amount"].num());
        out.recip_time_s = static_cast<float>((*rc)["exposureTimeS"].num());
        out.recip_ref_s = static_cast<float>((*rc)["referenceTimeS"].num());
        fill(out.recip_log_e_range, (*rc)["logERange"]);
    }

    const auto& dv = m["develop"];
    out.push = static_cast<float>(dv["push"].num());
    out.contrast = static_cast<float>(dv["contrast"].num(1.0));
    fill(out.fog, dv["fog"]);
    fill(out.dmax, dv["dmax"]);
    fill_ranges(out.d_range, dv["range"]);
    for (const auto& row : dv["pushTable"].array) {
        std::array<float, 10> r{};
        fill(r, row);
        out.push_table.push_back(r);
    }
    if (const auto* mods = dv.find("mods")) {
        fill(out.mod_shift, (*mods)["shift"]);
        fill(out.mod_gain, (*mods)["gain"]);
        fill(out.mod_fog, (*mods)["fog"]);
    }

    const auto& o = m["output"];
    const std::string kind = o["kind"].str();
    if (kind == "scan") out.kind = OutputKind::Scan;
    else if (kind == "projection") out.kind = OutputKind::Projection;
    else if (kind == "print") out.kind = OutputKind::Print;
    else if (kind == "paper") out.kind = OutputKind::Paper;
    else if (kind == "neutral") out.kind = OutputKind::Neutral;
    else {
        error = "Manifest: unknown output '" + kind + "'";
        return false;
    }
    fill(out.amount_max, o["amountMax"]);
    fill(out.scan_gamma, o["gamma"]);
    fill(out.filtration_cc, o["filtrationCC"]);
    out.brightness_ev = static_cast<float>(o["brightnessEv"].num());
    out.black_density = static_cast<float>(o["blackDensity"].num());
    out.curve_k = static_cast<float>(o["k"].num());
    out.curve_e0 = static_cast<float>(o["e0"].num());
    out.flare = static_cast<float>(o["flare"].num());
    fill(out.printer_points, o["printerPoints"]);
    fill(out.print_amount_max, o["printAmountMax"]);
    fill_ranges(out.print_log_e_range, o["printLogERange"]);
    fill(out.paper_times, o["times"]);
    out.paper_auto_scale = static_cast<float>(o["autoScale"].num(1.0));
    out.hue_keep = static_cast<float>(o["hueKeep"].num(1.0));
    out.hue_spread = static_cast<float>(o["hueSpread"].num(1.0));
    if (out.kind == OutputKind::Neutral) {
        for (size_t r = 0; r < 3; ++r)
            for (size_t c = 0; c < 3; ++c) out.neutral_to_rgb[r * 3 + c] = static_cast<float>(o["toRgb"][r][c].num());
        out.neutral_mid_grey = static_cast<float>(o["midGrey"].num(0.18));
        out.neutral_contrast = static_cast<float>(o["toneContrast"].num(1.0));
    }
    out.paper_exposure_ev = static_cast<float>(o["exposureEv"].num());
    out.paper_gamma_hard = static_cast<float>(o["gammaHard"].num());
    out.paper_gamma_soft = static_cast<float>(o["gammaSoft"].num());
    out.paper_dmax = static_cast<float>(o["dmax"].num());
    out.paper_density_max = static_cast<float>(o["densityMax"].num());

    // Keys of the creative blocks before Plan 3 and of the film data before Plan 5b (halation, adjacency effects, grain):
    // they are now in the block "modules" (module_bake.h)
    for (const char* key : {"graduated", "lightLeak", "multiExposure", "sabattier", "dodgeBurn", "halation", "adjacency",
                            "grain"})
        if (m.find(key)) return error = std::string("Manifest: ") + key + ": stale manifest, rebake", false;
    if (const auto* so = m.find("sceneOptics")) {  // light sources, input of the module scene_optics
        for (const auto& op : so->array) {
            PreviewTables::SceneOp s;
            s.op = op["op"].str();
            s.amount = static_cast<float>(op["amount"].num());
            if (const auto* r = op.find("radiiUm")) {
                for (double v : r->numbers()) s.radii_um.push_back(static_cast<float>(v));
                for (double v : op["weights"].numbers()) s.weights.push_back(static_cast<float>(v));
            } else if (s.op == "glow") {  // halo from two Gaussian kernels (0.6 at r/2, 0.4 at r)
                const float r = static_cast<float>(op["radiusUm"].num());
                s.radii_um = {0.5f * r, r};
                s.weights = {0.6f, 0.4f};
            } else if (s.op == "veil") {
                s.radii_um = {static_cast<float>(op["radiusUm"].num())};
                s.weights = {1.0f};
            } else {
                continue;  // stars, pinhole camera: not computed in the viewfinder
            }
            out.scene_ops.push_back(std::move(s));
        }
    }
    if (const auto* mb = m.find("modules"))  // bake result of the modules (module_bake.h)
        if (!read_modules_block(*mb, out, error)) return false;

    // Shapes that FilmPass::create indexes and the shader samples with fixed sizes (FILM-08); other tables only > 0
    static const std::map<std::string, std::vector<int>> kShapes = {
        {"a_lut", {3, 33, 33, 33, 4}}, {"b_lut", {33, 33, 33, 4}}, {"c_lut", {33, 33, 33, 4}},
        {"a_reach", {3, 64, 64}},      {"recip", {3, 512}},       {"d_curves", {3, 1024}},
        {"print_curves", {3, 1024}},   {"neutral_curves", {3, 1024}}, {"paper_view", {3, 1024}},
    };
    for (const auto& [name, info] : m["tables"].object) {
        Table t;
        for (double d : info["shape"].numbers()) t.shape.push_back(static_cast<int>(d));
        const auto want = kShapes.find(name);
        bool ok = !t.shape.empty() && (want == kShapes.end() || t.shape == want->second);
        for (int d : t.shape) ok = ok && d > 0;
        if (!ok) {
            std::string got;
            for (int d : t.shape) got += (got.empty() ? "" : ", ") + std::to_string(d);
            error = "Table " + name + ": shape (" + got + ") not allowed";
            return false;
        }
        auto it = files.find(info["file"].str());
        if (it == files.end()) {
            error = "Table " + name + ": file " + info["file"].str() + " is missing";
            return false;
        }
        const std::string& bytes = it->second;
        if (bytes.size() != t.count() * 2) {
            error = "Table " + name + ": " + std::to_string(bytes.size()) + " bytes instead of " + std::to_string(t.count() * 2);
            return false;
        }
        t.data.resize(t.count());
        std::memcpy(t.data.data(), bytes.data(), bytes.size());  // fp16 little endian (Android is little endian)
        out.tables.emplace(name, std::move(t));
    }
    for (const char* need : {"a_lut", "a_reach", "d_curves", "b_lut"}) {
        if (!out.table(need)) {
            error = std::string("Table ") + need + " is missing";
            return false;
        }
    }
    if (out.kind == OutputKind::Neutral && !out.table("neutral_curves")) {
        error = "Table neutral_curves is missing";
        return false;
    }
    return true;
}

bool load_from_directory(const std::string& dir, PreviewTables& out, std::string& error) {
    std::string manifest;
    if (!read_file(dir + "/manifest.json", manifest)) {
        error = "manifest.json is missing in " + dir;
        return false;
    }
    json::Value m;
    if (!json::parse(manifest, m, error)) return false;
    std::map<std::string, std::string> files;
    for (const auto& [name, info] : m["tables"].object) {
        std::string bytes;
        if (!read_file(dir + "/" + info["file"].str(), bytes)) {
            error = "File " + info["file"].str() + " is missing in " + dir;
            return false;
        }
        files.emplace(info["file"].str(), std::move(bytes));
    }
    return load_from_memory(manifest, files, out, error);
}

void push_values(const PreviewTables& t, float push, std::array<float, 3>& shift, std::array<float, 3>& gain,
                 std::array<float, 3>& dfog) {
    const auto& rows = t.push_table;
    std::array<float, 10> row{};
    if (rows.empty()) {
        row = {0, 0, 0, 0, 1, 1, 1, 0, 0, 0};
    } else if (push <= rows.front()[0]) {
        row = rows.front();
    } else if (push >= rows.back()[0]) {
        row = rows.back();
    } else {
        for (size_t i = 1; i < rows.size(); ++i) {
            if (push <= rows[i][0]) {
                const float a = (push - rows[i - 1][0]) / (rows[i][0] - rows[i - 1][0]);
                for (size_t j = 0; j < 10; ++j) row[j] = rows[i - 1][j] + a * (rows[i][j] - rows[i - 1][j]);
                break;
            }
        }
    }
    for (size_t i = 0; i < 3; ++i) {
        shift[i] = row[1 + i] + t.mod_shift[i];
        gain[i] = row[4 + i] * t.mod_gain[i];
        dfog[i] = row[7 + i] + t.mod_fog[i];
    }
}

}  // namespace nlg::preview
