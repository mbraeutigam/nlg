// Preset packs and baking of the preview tables on the device (docs/12 §5). Implementation of
// lab/nlglab/pack_bake.py: illuminant from the color temperature, A = R(c) · W · s/s_eff in the model grid,
// B from dye, scanner, print and paper spectra. No fit; the result is the same structure as
// a manifest exported by the lab (PreviewTables) and runs through the same film pass.
#pragma once

#include <array>
#include <map>
#include <stdexcept>
#include <limits>
#include <string>
#include <vector>

#include "util/json.h"
#include "film/tables.h"

namespace nlg::preview {

struct Array {
    std::vector<int> shape;
    std::vector<double> data;
    size_t count() const { return data.size(); }
};

// Creative blocks when baking (docs/13): attachment filters (short names from creative.json, in this order in front of
// the lens) and aging (short name, empty = fresh film).
struct BakeOptions {
    double exposure_index = 0.0;  // 0 = nominal sensitivity
    double shutter_s = 1.0 / 125.0;
    std::vector<std::string> filters;
    std::string aging;
    bool cross = false;  // cross processing: output from crossOutputs in index.json
    // Adjustments (docs/12 M5, lab/nlglab/pack_adjust.py): whole groups from another film (group → film:
    // halation, sharpness, grain, reciprocity) and baked values per the schema ("halation.radiusUm" → value).
    std::vector<std::pair<std::string, std::string>> groups;
    std::vector<std::pair<std::string, double>> values;
    bool adjusted() const { return !groups.empty() || !values.empty(); }
    // Creative blocks in the viewfinder (docs/13 §7, lab/nlglab/pack_creative.py): short names from creative.json
    // ("modules") and changed values ("graduated.angleDeg" → value, prefix = plugin short name, the path after it may
    // contain dots: "light-leak.attenuation.green"). Values are number, switch, text or list (R46).
    std::vector<std::string> modules;
    std::vector<std::pair<std::string, json::Value>> module_values;
    double f_number = 0.0;  // aperture of the virtual camera (0 = reference aperture of the block)
    // Double exposure (docs/26): EV of the last and of the earlier partial exposures; NaN = evEach of the block
    double multi_ev_last = std::numeric_limits<double>::quiet_NaN(), multi_ev_others = std::numeric_limits<double>::quiet_NaN();
    // Position of the earlier exposures (docs/26 §6): matrix a b c d (row by row), offset in fractions of the long side,
    // in the position of the sensor (raw)
    bool multi_xform = false;
    double multi_m[4]{1, 0, 0, 1}, multi_t[2]{};
};

// Reads adjustments from JSON: {"groups": {"grain": "bwneutral400"}, "values": {"halation.radiusUm": 200}} and
// creative blocks {"modules": [...], "moduleValues": {"graduated.angleDeg": 30}, "fNumber": 2.8}.
// Empty text = none. Switches (true/false) in "values" become 1/0. "moduleValues" takes finite numbers, switches,
// texts and lists (arbitrary JSON values inside); null and objects are an error ("Value <key>: type not allowed"),
// as is a key without a dot ("Block value <key>: name without plugin").
bool parse_adjust(const std::string& text, BakeOptions& options, std::string& error);

// Pack format: formatVersion 1 in index.json and wavelength grid 380 … 780 nm in 5 nm steps in basis.json.
bool check_pack_format(const json::Value& index, const json::Value& basis, std::string& error);
// Factory settings of the live controls from film.json "defaults" (qualified names <module>.<control>, docs/33 §3.1,
// §4.2, docs/45) appended to out in file order. An unknown name (also an old name like lateralCa) is an
// error "Film <film>: unknown factory setting <name>", a value that is not a number is an error
// "Film <film>: factory setting <name> is not a number".
bool read_film_defaults(const json::Value& film_info, const std::string& film,
                        std::vector<std::pair<std::string, float>>& out, std::string& error);

// Array name of part (film, output, basis) for the bake. Missing: throws MissingArray "<part> part: array <name> is
// missing", which Pack::bake returns as its error (FILM-09; before, the text of std::map::at reached the user).
struct MissingArray : std::runtime_error {
    using std::runtime_error::runtime_error;
};
const Array& need_array(const std::map<std::string, Array>& arrays, const char* part, const char* name);

// Shape of a known table from film.json, output.json or basis.json; unknown names are not checked.
bool check_array_shape(const std::string& name, const std::vector<int>& shape, std::string& error);

// Adoptable group from schema.json: name, plugins of the group (objects in film.json and prefixes of the values), files
// from groupFiles
struct SchemaGroup {
    std::string name;
    std::vector<std::string> plugins, files;
};

// Reads schema.json (docs/12 M5, format 2): baked values ("plugin.path" with device == "bake") including value range and
// the adoptable groups. A plugin with "module" finds its parameters in modules[module].params, a core plugin in
// its own params. A format other than 2 is an error, as is a plugin that refers to a selectable module
// (module_table: selectable): its values come from moduleValues and never become baked values (like
// export_schema in the lab).
bool read_schema(const json::Value& schema, std::vector<std::string>& bake_keys,
                 std::map<std::string, std::pair<double, double>>& bake_ranges, std::vector<SchemaGroup>& groups,
                 std::string& error);

class Pack {
public:
    // Loads basis/, index.json and pairs.json; films and outputs on demand.
    bool open(const std::string& root, std::string& error);

    // Bakes the preview tables for film × output under an illuminant (color temperature in K).
    bool bake(const std::string& film, const std::string& output, double cct_k, PreviewTables& out, std::string& error,
              const BakeOptions& options = {}) const;

    // Spectral transmission of an attachment filter (81 values), like lab plugins.filters.transmission.
    static bool filter_transmission(const json::Value& values, std::vector<double>& t, std::string& error);

    // Normalized illuminant (Y of the white reflector = 1), 81 values 380 … 780 nm.
    std::vector<double> illuminant_from_cct(double cct_k) const;

private:
    struct Part {
        json::Value info;
        std::map<std::string, Array> arrays;
    };
    bool load_part(const std::string& dir, const std::string& json_name, Part& out, std::string& error) const;
    bool bake_impl(const std::string& film, const std::string& output, double cct_k, PreviewTables& out,
                   std::string& error, const BakeOptions& options) const;
    // Read a pack file and check it against the signature (docs/01 §9): only listed files with matching SHA-256.
    bool read_signed(const std::string& path, std::string& out, std::string& error) const;
    std::map<std::string, std::string> signed_;  // relative path → SHA-256 (hex)
    // Adopt groups and change baked values (before baking, on the film data)
    bool adjust_film(Part& film, const BakeOptions& options, std::string& error) const;

    std::string root_;
    const json::Value* creative_entry(const char* list, const std::string& id) const;

    // From schema.json (read_schema): baked values ("plugin.path" with device == "bake") and adoptable groups
    bool is_bake_key(const std::string& key) const;
    std::vector<std::string> bake_keys_;
    // Range of the baked values from schema.json ("range"); values outside are clamped to it when baking
    std::map<std::string, std::pair<double, double>> bake_ranges_;
    std::vector<SchemaGroup> groups_;

    json::Value index_, pairs_, creative_;
    Part basis_;
};

// Store a table in fp16 (float_to_half) under name in out.tables
void put_table(PreviewTables& out, const std::string& name, std::vector<int> shape, const std::vector<double>& values);

// fp32 → fp16 (round to nearest, ties to even), like numpy astype(float16).
uint16_t float_to_half(float f);
// count pixels XYZ (3 floats) → RGBA fp16 with alpha 1. The same values as float_to_half per channel (rounding to the
// nearest, ties to even); on arm64 with the processor's conversion instruction, four values at once. NaN becomes 0,
// values beyond ±65504 (also Inf) are clamped to it.
void xyz_to_half_rgba(const float* xyz, uint16_t* rgba, size_t count);

}  // namespace nlg::preview
