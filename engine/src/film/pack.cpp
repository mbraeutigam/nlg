#include "film/pack.h"

#if defined(__aarch64__)
#include <arm_neon.h>
#endif

#include "util/crypto.h"
#include "film/film_settings_fields.h"
#include "film/pack_key.h"
#include "util/mat3.h"
#include "film/module.h"
#include "film/module_bake.h"
#include "util/parallel.h"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <functional>

namespace nlg::preview {
namespace {

constexpr int kNB = 33;
constexpr int kND = 1024;
constexpr int kNW = 81;  // 380 … 780 nm in 5 nm steps
constexpr size_t kBakeBlock = 256;  // grid points per block of parallel_elements in Pack::bake
// Light cast in scanLook (like lab plugins.scan): share that stays, and brightness weights
constexpr double kScanCastKeep = 1.0;
constexpr double kLookWeights[3] = {0.25, 0.5, 0.25};
constexpr double kCastLuma[3] = {0.2126, 0.7152, 0.0722};  // Rec. 709

using develop::inverse;
using develop::kCat16;
using develop::kSrgbFromXyz;
using develop::Mat3;
using develop::mul;

Mat3 mat3(const json::Value& v) {
    Mat3 m{};
    for (size_t i = 0; i < 3; ++i)
        for (size_t j = 0; j < 3; ++j) m[i][j] = v[i][j].num();
    return m;
}

template <size_t N>
std::array<double, N> vec(const json::Value& v) {
    std::array<double, N> r{};
    for (size_t i = 0; i < N; ++i) r[i] = v[i].num();
    return r;
}

// Grid of the dye amounts like np.meshgrid(b, g, r, indexing="ij"): index (bi, gi, ri), r fastest
std::array<double, 3> grid_point(int idx, const std::array<double, 3>& amax) {
    const int ri = idx % kNB, gi = (idx / kNB) % kNB, bi = idx / (kNB * kNB);
    auto ax = [&](int k, int c) { return amax[c] * k / (kNB - 1); };
    return {ax(ri, 0), ax(gi, 1), ax(bi, 2)};
}

// Neutral output (film "Standard", docs/45; lab/nlglab/neutral.py rel_table): relative exposure
// 0.18 · 10^(log H − log H_gray) per layer at the densities 0 … amax[k] in kND steps. The inversion takes a
// support point of the curve only if its density is more than 1e−6 above the last one taken (flat pieces have
// no inversion), linear in between, clamped outside. At the top it ends at the last point where the curve still rises with
// at least kNeutralGammaMin (flat shoulder: density noise would lead to huge exposure differences).
constexpr double kNeutralGammaMin = 0.3;   // like lab neutral.GAMMA_MIN

std::vector<double> neutral_rel_table(const Array& curves, const json::Value& ranges, double log10_h_mid,
                                      const std::array<double, 3>& amax) {
    std::vector<double> out(size_t(3) * kND);
    for (int k = 0; k < 3; ++k) {
        const double lo = ranges[size_t(k)][0].num(), hi = ranges[size_t(k)][1].num();
        const double* d = &curves.data[size_t(k) * kND];
        const double step = (hi - lo) / (kND - 1);
        int end = kND - 1;
        for (int j = kND - 1; j >= 1; --j)
            if ((d[j] - d[j - 1]) / step >= kNeutralGammaMin) {
                end = j;
                break;
            }
        std::vector<double> dp{d[0]}, xp{lo};
        for (int j = 1; j <= end; ++j)
            if (d[j] > dp.back() + 1e-6) {
                dp.push_back(d[j]);
                xp.push_back(lo + (hi - lo) * j / (kND - 1));
            }
        for (int i = 0; i < kND; ++i) {
            const double a = amax[size_t(k)] * i / (kND - 1);
            double x;
            if (a <= dp.front()) {
                x = xp.front();
            } else if (a >= dp.back()) {
                x = xp.back();
            } else {
                const size_t j = size_t(std::upper_bound(dp.begin(), dp.end(), a) - dp.begin());
                const double t = (a - dp[j - 1]) / (dp[j] - dp[j - 1]);
                x = xp[j - 1] + t * (xp[j] - xp[j - 1]);
            }
            out[size_t(k) * kND + size_t(i)] = 0.18 * std::pow(10.0, x - log10_h_mid);
        }
    }
    return out;
}

// --- Editing JSON values for the adjustments -------------------------------------------------------

json::Value* member(json::Value& o, std::string_view key) {
    for (auto& kv : o.object)
        if (kv.first == key) return &kv.second;
    return nullptr;
}

void set_member(json::Value& o, const std::string& key, json::Value v) {
    if (json::Value* m = member(o, key)) *m = std::move(v);
    else {
        o.type = json::Value::Type::Object;
        o.object.emplace_back(key, std::move(v));
    }
}

void erase_member(json::Value& o, std::string_view key) {
    o.object.erase(std::remove_if(o.object.begin(), o.object.end(), [&](const auto& kv) { return kv.first == key; }),
                   o.object.end());
}

json::Value number(double d) {
    json::Value v;
    v.type = json::Value::Type::Number;
    v.number = d;
    return v;
}

int layer_index(std::string_view name) {
    return name == "red" ? 0 : name == "green" ? 1 : name == "blue" ? 2 : -1;
}

constexpr double kRecipMaxStops = 8.0;  // like lab plugins.reciprocity.MAX_STOPS

// Reciprocity table for a film of different speed: f'(log E) = f(log E − Δ), continued linearly outside
// (like lab pack_adjust.shift_reciprocity), limited to 0 … 8 stops.
void shift_reciprocity(Array& a, double lo, double hi, double delta) {
    const int layers = a.shape[0], n = a.shape[1];
    const double step = (hi - lo) / (n - 1);
    std::vector<double> out(a.data.size());
    for (int i = 0; i < layers; ++i)
        for (int k = 0; k < n; ++k) {
            const double q = (lo + k * step - delta - lo) / step;
            const int j = std::clamp(static_cast<int>(std::floor(q)), 0, n - 2);
            const double f = q - j;
            const double v = a.data[size_t(i) * n + j] * (1.0 - f) + a.data[size_t(i) * n + j + 1] * f;
            out[size_t(i) * n + k] = std::clamp(v, 0.0, kRecipMaxStops);
        }
    a.data = std::move(out);
}

// Adopted grain keeps the layer structure of the own film (02 §7, like lab pack_adjust._fit_grain_layers):
// black-and-white grain on color film = the same grains in all three layers, color grain on black-and-white = green layer.
void fit_grain_layers(json::Value& grain, bool own_mono) {
    const bool donor_mono = grain["monochrome"].flag();
    if (donor_mono == own_mono || grain["layers"].size() == 0) return;
    const auto dmax = grain["densityMax"].array;
    const auto layers = grain["layers"].array;
    json::Value list, lays;
    list.type = lays.type = json::Value::Type::Array;
    json::Value shared;
    shared.type = json::Value::Type::Bool;
    if (donor_mono) {
        for (int k = 0; k < 3; ++k) {
            list.array.push_back(dmax.at(0));
            lays.array.push_back(layers.at(0));
        }
        shared.boolean = true;
    } else {
        list.array.push_back(dmax.at(1));
        lays.array.push_back(layers.at(1));
        shared.boolean = false;
    }
    set_member(grain, "densityMax", list);
    set_member(grain, "layers", lays);
    set_member(grain, "sharedPattern", shared);
    json::Value b;
    b.type = json::Value::Type::Bool;
    b.boolean = own_mono;
    set_member(grain, "monochrome", b);
}

// Coarse and fine part of the density d (like lab Grain.split, split = low, high, scale).
std::pair<double, double> grain_split(double d, const std::vector<double>& split, bool reversal) {
    const double e = std::exp(-std::max(d, 0.0) / split[2]);
    const double share = split[1] + (split[0] - split[1]) * (reversal ? 1.0 - e : e);
    const double coarse = d * share;
    return {coarse, d - coarse};
}

// Adopted grain keeps the process of the own film (02 §7, like lab pack_adjust._fit_grain_process): for a donor of the
// other process, D-max per layer from the own film's D-max with the own process, masses scaled so that the analytic
// grain variance at D = 1 stays that of the donor. Same process: no change.
void fit_grain_process(json::Value& grain, const json::Value& own) {
    const bool rev = own["reversal"].flag(), donor_rev = grain["reversal"].flag();
    if (rev == donor_rev) return;
    const std::vector<double> split = grain["split"].numbers(), all = own["allDensityMax"].numbers();
    const bool mono = grain["monochrome"].flag();
    const size_t count = mono ? 1 : 3;
    json::Value* layers = member(grain, "layers");
    if (split.size() < 3 || all.size() < 3 || !layers || layers->array.size() < count) return;
    const double n = grain["n"].num();
    const auto [c0, f0] = grain_split(1.0, split, donor_rev);
    const auto [c1, f1] = grain_split(1.0, split, rev);
    for (size_t slot = 0; slot < count; ++slot) {
        json::Value& lay = layers->array[slot];
        const std::vector<double> dm = lay["dmax"].numbers(), m = lay["mass"].numbers();
        if (dm.size() < 2 || m.size() < 2) continue;
        const auto [dc, df] = grain_split(all[mono ? 1 : slot], split, rev);
        const double v0 = m[0] * c0 * (1.0 + n * c0 / std::max(dm[0], 1e-6)) +
                          m[1] * f0 * (1.0 + n * f0 / std::max(dm[1], 1e-6));
        const double v1 = m[0] * c1 * (1.0 + n * c1 / std::max(dc, 1e-6)) +
                          m[1] * f1 * (1.0 + n * f1 / std::max(df, 1e-6));
        const double q = v0 / std::max(v1, 1e-12);
        json::Value dl, ml;
        dl.type = ml.type = json::Value::Type::Array;
        dl.array = {number(dc), number(df)};
        ml.array = {number(m[0] * q), number(m[1] * q)};
        set_member(lay, "dmax", dl);
        set_member(lay, "mass", ml);
    }
    json::Value b;
    b.type = json::Value::Type::Bool;
    b.boolean = rev;
    set_member(grain, "reversal", b);
}

}  // namespace

bool Pack::is_bake_key(const std::string& key) const {
    return std::find(bake_keys_.begin(), bake_keys_.end(), key) != bake_keys_.end();
}

bool parse_adjust(const std::string& text, BakeOptions& o, std::string& error) {
    if (text.empty()) return true;
    json::Value v;
    if (!json::parse(text, v, error)) return error = "Adjustments: " + error, false;
    for (const auto& [group, film] : v["groups"].object) {
        if (film.type != json::Value::Type::String) return error = "Group " + group + ": film expected", false;
        o.groups.emplace_back(group, film.str());
    }
    for (const auto& [key, val] : v["values"].object) {
        if (val.type == json::Value::Type::Bool) o.values.emplace_back(key, val.boolean ? 1.0 : 0.0);
        else if (val.is_number() && std::isfinite(val.number)) o.values.emplace_back(key, val.number);
        else return error = "Value " + key + ": number expected", false;
    }
    // Creative blocks (docs/13 §7): {"modules": ["verlauf2-weich"], "moduleValues": {"graduated.angleDeg": 30},
    // "fNumber": 2.8}
    for (const auto& m : v["modules"].array) {
        if (m.type != json::Value::Type::String) return error = "Block: short name expected", false;
        o.modules.push_back(m.str());
    }
    for (const auto& [key, val] : v["moduleValues"].object) {
        if (!check_module_value(key, val, error)) return false;
        o.module_values.emplace_back(key, val);
    }
    o.f_number = v["fNumber"].num(0.0);
    if (!std::isfinite(o.f_number)) return error = "fNumber: finite number expected", false;
    // Long exposure (docs/25 §4): total duration for reciprocity instead of the time of the single frame
    if (const double s = v["shutterS"].num(0.0); s > 0.0 && std::isfinite(s)) o.shutter_s = s;
    // Double exposure (docs/26): [EV of the last, EV of the earlier ones]
    if (const auto& m = v["multiEv"]; m.array.size() == 2 && m.array[0].is_number() && m.array[1].is_number()) {
        if (!std::isfinite(m.array[0].number) || !std::isfinite(m.array[1].number))
            return error = "multiEv: finite number expected", false;
        o.multi_ev_last = m.array[0].number;
        o.multi_ev_others = m.array[1].number;
    }
    if (const auto& x = v["multiTransform"]; x.array.size() == 6) {
        for (int i = 0; i < 6; ++i)
            if (!x.array[size_t(i)].is_number() || !std::isfinite(x.array[size_t(i)].number))
                return error = "multiTransform: finite number expected", false;
        for (int i = 0; i < 4; ++i) o.multi_m[i] = x.array[size_t(i)].number;
        o.multi_t[0] = x.array[4].number;
        o.multi_t[1] = x.array[5].number;
        o.multi_xform = true;
    }
    return true;
}

bool Pack::adjust_film(Part& f, const BakeOptions& opt, std::string& error) const {
    json::Value& info = f.info;
    const json::Value original = info;  // density range and sensitivity of the own film
    if (!member(info, "values")) set_member(info, "values", json::Value{json::Value::Type::Object});
    for (const auto& [group, donor_id] : opt.groups) {
        const auto def = std::find_if(groups_.begin(), groups_.end(), [&](const SchemaGroup& d) { return group == d.name; });
        if (def == groups_.end()) return error = "Group " + group + " cannot be applied", false;
        Part donor;
        if (!load_part(root_ + "/films/" + donor_id, "film.json", donor, error)) return false;
        for (const std::string& key : def->plugins) {  // one object of the same name per plugin in film.json
            if (const json::Value* d = donor.info.find(key)) set_member(info, key, *d);
            else erase_member(info, key);
        }
        for (const std::string& name : def->files) {
            auto it = donor.arrays.find(name);
            if (it != donor.arrays.end()) f.arrays[name] = it->second;
        }
        if (group == "grain" && info.find("grain") && original.find("grain")) {
            json::Value& g = *member(info, "grain");
            set_member(g, "allDensityMax", original["grain"]["allDensityMax"]);
            fit_grain_layers(g, original["grain"]["monochrome"].flag());
            fit_grain_process(g, original["grain"]);
        }
        if (group == "reciprocity" && info.find("reciprocity") && f.arrays.count("recip")) {
            const json::Value& range = info["reciprocity"]["logERange"];
            shift_reciprocity(f.arrays["recip"], range[0].num(), range[1].num(),
                              original["log10HMidBox"].num() - donor.info["log10HMidBox"].num());
        }
        json::Value& own = *member(info, "values");
        for (const std::string& plugin : def->plugins) {
            const std::string prefix = plugin + ".";
            own.object.erase(std::remove_if(own.object.begin(), own.object.end(),
                                            [&](const auto& kv) { return kv.first.rfind(prefix, 0) == 0; }),
                             own.object.end());
            for (const auto& kv : donor.info["values"].object)
                if (kv.first.rfind(prefix, 0) == 0) own.object.push_back(kv);
        }
        if (group == "grain" && info.find("grain")) {
            set_member(own, "grain.monochrome", info["grain"]["monochrome"]);
            if (const json::Value* p = original["values"].find("grain.process")) set_member(own, "grain.process", *p);
        }
    }
    for (const auto& [key, raw] : opt.values) {
        if (!is_bake_key(key)) return error = key + " cannot be changed on the device", false;
        // Foreign recipes must not smuggle in values outside the schema (huge radii = tens of thousands of
        // samples per pixel); clamped instead of rejected, so saved recipes with edge values still load
        double value = raw;
        if (const auto r = bake_ranges_.find(key); r != bake_ranges_.end())
            value = std::clamp(value, r->second.first, r->second.second);
        const size_t dot = key.find('.');
        const std::string plugin = key.substr(0, dot), rest = key.substr(dot + 1);
        json::Value* obj = member(info, plugin);
        if (!obj) return error = key + ": the film has no " + plugin, false;
        json::Value& own = *member(info, "values");
        // Special cases of the storage in film.json (like lab pack.export_film): animatePreview is called "animate" there
        // and is a switch, adjacency.amount is stored multiplied by the preset scale. Everything else,
        // including grain.sizeFactor, stands under its path in the plugin's object.
        if (key == "grain.animatePreview") {
            json::Value b;
            b.type = json::Value::Type::Bool;
            b.boolean = value != 0.0;
            set_member(*obj, "animate", b);
        } else if (const size_t d2 = rest.find('.'); d2 != std::string::npos) {  // value per layer
            const std::string name = rest.substr(0, d2);
            const int k = layer_index(std::string_view(rest).substr(d2 + 1));
            json::Value* arr = member(*obj, name);
            if (k < 0 || !arr || arr->array.size() < 3) return error = key + ": unknown layer", false;
            const double scale = key.rfind("adjacency.amount.", 0) == 0 ? own["adjacency.scale"].num(1.0) : 1.0;
            arr->array[size_t(k)] = number(value * scale);  // adjacency effects: in the pack with the preset scale
        } else {
            set_member(*obj, rest, number(value));
        }
        set_member(own, key, number(value));
    }
    return true;
}

uint16_t float_to_half(float f) {
    uint32_t x;
    std::memcpy(&x, &f, 4);
    const uint32_t sign = (x >> 16) & 0x8000u;
    const int32_t exp = static_cast<int32_t>((x >> 23) & 0xFF) - 127 + 15;
    uint32_t mant = x & 0x7FFFFFu;
    if (((x >> 23) & 0xFF) == 0xFF) return static_cast<uint16_t>(sign | 0x7C00u | (mant ? 0x200u : 0u));  // Inf/NaN
    if (exp >= 31) return static_cast<uint16_t>(sign | 0x7C00u);                                         // overflow
    if (exp <= 0) {  // subnormal or 0
        if (exp < -10) return static_cast<uint16_t>(sign);
        mant |= 0x800000u;
        const uint32_t shift = static_cast<uint32_t>(14 - exp);
        uint32_t half = mant >> shift;
        const uint32_t rest = mant & ((1u << shift) - 1u), mid = 1u << (shift - 1);
        if (rest > mid || (rest == mid && (half & 1u))) ++half;
        return static_cast<uint16_t>(sign | half);
    }
    uint32_t half = (static_cast<uint32_t>(exp) << 10) | (mant >> 13);
    const uint32_t rest = mant & 0x1FFFu;
    if (rest > 0x1000u || (rest == 0x1000u && (half & 1u))) ++half;  // carry into the exponent is correct
    return static_cast<uint16_t>(sign | half);
}

void xyz_to_half_rgba(const float* xyz, uint16_t* rgba, size_t count) {
    // NaN → 0 and clamp to the fp16 range (FILM-06): a NaN or Inf pixel would spread over the whole blur radius of the
    // prepasses (halation, adjacency) and end as a black block. Finite values in range are unchanged.
    constexpr float kMax = 65504.0f;
    const uint16_t one = float_to_half(1.0f);
    size_t i = 0;
#if defined(__aarch64__)
    // Load four floats per pixel (the fourth already belongs to the next pixel and is replaced by 1); the last
    // pixel runs separately below, so nothing behind the buffer is read.
    const float32x4_t lo = vdupq_n_f32(-kMax), hi = vdupq_n_f32(kMax), zero = vdupq_n_f32(0.0f);
    for (; i + 1 < count; ++i) {
        float32x4_t v = vsetq_lane_f32(1.0f, vld1q_f32(xyz + i * 3), 3);
        v = vbslq_f32(vceqq_f32(v, v), v, zero);  // NaN is not equal to itself
        v = vminq_f32(vmaxq_f32(v, lo), hi);
        vst1_u16(rgba + i * 4, vreinterpret_u16_f16(vcvt_f16_f32(v)));
    }
#endif
    for (; i < count; ++i) {
        for (int c = 0; c < 3; ++c) {
            const float v = xyz[i * 3 + c];
            rgba[i * 4 + c] = float_to_half(v == v ? std::clamp(v, -kMax, kMax) : 0.0f);
        }
        rgba[i * 4 + 3] = one;
    }
}

bool check_pack_format(const json::Value& index, const json::Value& basis, std::string& error) {
    const json::Value& v = index["formatVersion"];
    if (!v.is_number() || v.number != 1.0) return error = "index.json: formatVersion is missing or not 1", false;
    const json::Value& w = basis["wavelengths"];
    if (w.size() != 3 || w[0].num(-1) != 380.0 || w[1].num(-1) != 780.0 || w[2].num(-1) != 5.0)
        return error = "basis.json: wavelength grid must be [380, 780, 5]", false;
    return true;
}

bool read_schema(const json::Value& schema, std::vector<std::string>& bake_keys,
                 std::map<std::string, std::pair<double, double>>& bake_ranges, std::vector<SchemaGroup>& groups,
                 std::string& error) {
    bake_keys.clear();
    bake_ranges.clear();
    groups.clear();
    const json::Value& v = schema["formatVersion"];
    if (!v.is_number() || v.number != 2.0) return error = "schema.json: format 2 expected", false;
    // Order of the plugins as in the schema; a plugin of a module has its parameters in modules[module]
    for (const auto& [plugin, def] : schema["plugins"].object) {
        const json::Value* params = &def["params"];
        if (const json::Value& mod = def["module"]; !mod.is_null()) {
            // block values of selectable modules come from moduleValues, never from film.json (BAKE_KEYS in the lab)
            int count = 0;
            const ModuleInfo* table = module_table(&count);
            for (int i = 0; i < count; ++i)
                if (table[i].selectable && mod.str() == table[i].id)
                    return error = "schema.json: selectable module " + mod.str() +
                                   " in the schema; block values come from moduleValues",
                           false;
            const json::Value& entry = schema["modules"][mod.str()];
            if (!entry.is_object()) return error = "schema.json: module " + mod.str() + " is missing (plugin " + plugin + ")", false;
            if (entry["plugin"].str() != plugin)
                return error = "schema.json: modules." + mod.str() + ".plugin is \"" + entry["plugin"].str() +
                               "\", expected \"" + plugin + "\"",
                       false;
            params = &entry["params"];
            if (!params->is_array())
                return error = "schema.json: modules." + mod.str() + ".params is missing or not a list", false;
        }
        for (const auto& p : params->array)
            if (p["device"].str() == "bake") {
                bake_keys.push_back(plugin + "." + p["path"].str());
                const json::Value& r = p["range"];
                if (r.array.size() == 2 && r.array[0].is_number() && r.array[1].is_number() &&
                    r.array[0].number <= r.array[1].number)
                    bake_ranges[bake_keys.back()] = {r.array[0].number, r.array[1].number};
            }
    }
    for (const auto& g : schema["mixable"].array) {
        SchemaGroup group{g.str(), {}, {}};
        for (const auto& [plugin, def] : schema["plugins"].object)
            if (def["group"].str() == group.name) group.plugins.push_back(plugin);
        for (const auto& f : schema["groupFiles"][group.name].array) group.files.push_back(f.str());
        groups.push_back(std::move(group));
    }
    return true;
}

bool read_film_defaults(const json::Value& film_info, const std::string& film,
                        std::vector<std::pair<std::string, float>>& out, std::string& error) {
    for (const auto& [name, v] : film_info["defaults"].object) {
        if (core::film_setting_index_qualified(name) < 0)
            return error = "Film " + film + ": unknown factory setting " + name, false;
        if (!v.is_number()) return error = "Film " + film + ": factory setting " + name + " is not a number", false;
        out.emplace_back(name, static_cast<float>(v.number));
    }
    return true;
}

bool check_array_shape(const std::string& name, const std::vector<int>& shape, std::string& error) {
    // Expected shapes (-1: any, but > 0), as the lab exports them (lab/nlglab/pack.py). a_reach and recip are fixed:
    // film_common.glsl samples them with the texel centres of 64 and 512 entries (FILM-05).
    static const std::map<std::string, std::vector<int>> kShapes = {
        {"a_coeffs", {3, 33, 33, 33, 3}}, {"a_scale", {3, 33, 33, 33}}, {"a_reach", {3, 64, 64}},
        {"cmfs", {kNW, 3}}, {"d_series", {3, kNW}},
        {"layer_response", {kNW, 3}}, {"d_curves", {3, kND}}, {"dyes", {3, kNW}}, {"base", {kNW}}, {"recip", {3, 512}},
        {"response", {3, kNW}}, {"kernels", {kNW, 4}}, {"paper_dyes", {3, kNW}}, {"paper_base", {kNW}},
        {"view_weights", {kNW, 3}}, {"print_w", {kNW, 3}}, {"print_curves", {3, kND}}, {"print_dyes", {3, kNW}},
        {"print_base", {kNW}},
    };
    auto it = kShapes.find(name);
    if (it == kShapes.end()) return true;
    bool ok = shape.size() == it->second.size();
    for (size_t i = 0; ok && i < shape.size(); ++i) ok = shape[i] > 0 && (it->second[i] < 0 || shape[i] == it->second[i]);
    if (ok) return true;
    std::string want, got;
    for (int d : it->second) want += (want.empty() ? "" : ", ") + (d < 0 ? std::string("*") : std::to_string(d));
    for (int d : shape) got += (got.empty() ? "" : ", ") + std::to_string(d);
    return error = name + ": shape (" + got + "), expected (" + want + ")", false;
}

bool Pack::load_part(const std::string& dir, const std::string& json_name, Part& out, std::string& error) const {
    std::string text;
    if (!read_signed(dir + "/" + json_name, text, error)) return false;
    if (!json::parse(text, out.info, error)) return error = json_name + ": " + error, false;
    for (const auto& [name, desc] : out.info["files"].object) {
        std::string bytes;
        if (!read_signed(dir + "/" + desc["file"].str(), bytes, error)) return false;
        Array a;
        size_t n = 1;
        for (double d : desc["shape"].numbers()) {
            a.shape.push_back(static_cast<int>(d));
            n *= static_cast<size_t>(d);
        }
        if (!check_array_shape(name, a.shape, error)) return false;
        if (bytes.size() != n * 4) return error = name + ": wrong size", false;
        a.data.resize(n);
        for (size_t i = 0; i < n; ++i) {
            float v;
            std::memcpy(&v, bytes.data() + i * 4, 4);
            a.data[i] = v;
        }
        out.arrays.emplace(name, std::move(a));
    }
    return true;
}

bool Pack::read_signed(const std::string& path, std::string& out, std::string& error) const {
    if (path.compare(0, root_.size() + 1, root_ + "/") != 0) return error = "Path outside the pack: " + path, false;
    const std::string rel = path.substr(root_.size() + 1);
    auto it = signed_.find(rel);
    if (it == signed_.end()) return error = rel + " is not signed", false;
    if (!read_file(path, out)) return error = rel + " is missing", false;
    const auto h = crypto::sha256(reinterpret_cast<const uint8_t*>(out.data()), out.size());
    if (crypto::hex(h.data(), h.size()) != it->second) return error = rel + " was modified (signature mismatch)", false;
    return true;
}

bool Pack::open(const std::string& root, std::string& error) {
    root_ = root;
    signed_.clear();
    // Signature (docs/01 §9): Ed25519 over the list of the file hashes, with the built-in public key
    std::string text;
    json::Value sig, payload;
    if (!read_file(root + "/signature.json", text)) return error = "Pack not signed (signature.json is missing)", false;
    if (!json::parse(text, sig, error)) return error = "signature.json: " + error, false;
    const std::string& body = sig["payload"].str();
    uint8_t s[64], pk[32];
    if (!crypto::from_hex(sig["signature"].str(), s, 64) || !crypto::from_hex(kPackPublicKey, pk, 32) ||
        !crypto::ed25519_verify(s, reinterpret_cast<const uint8_t*>(body.data()), body.size(), pk))
        return error = "Pack signature invalid", false;
    if (!json::parse(body, payload, error)) return error = "Signature: " + error, false;
    if (payload["format"].str() != "nlg.packsig/1") return error = "Signature: unknown format", false;
    for (const auto& [rel, hash] : payload["files"].object) signed_[rel] = hash.str();
    if (!read_signed(root + "/index.json", text, error) || !json::parse(text, index_, error)) return error = "index.json: " + error, false;
    if (!read_signed(root + "/pairs.json", text, error) || !json::parse(text, pairs_, error)) return error = "pairs.json: " + error, false;
    creative_ = json::Value{};
    if (signed_.count("creative.json")) {
        if (!read_signed(root + "/creative.json", text, error) || !json::parse(text, creative_, error))
            return error = "creative.json: " + error, false;
    }
    // Schema (docs/12 M5): which values change when baking and which groups can be adopted. Without
    // schema.json no adjustments are possible.
    bake_keys_.clear();
    bake_ranges_.clear();
    groups_.clear();
    if (signed_.count("schema.json")) {
        json::Value schema;
        if (!read_signed(root + "/schema.json", text, error) || !json::parse(text, schema, error))
            return error = "schema.json: " + error, false;
        if (!read_schema(schema, bake_keys_, bake_ranges_, groups_, error)) return false;
    }
    if (!load_part(root + "/basis", "basis.json", basis_, error)) return false;
    return check_pack_format(index_, basis_.info, error);
}

const json::Value* Pack::creative_entry(const char* list, const std::string& id) const {
    for (const auto& e : creative_[list].array)
        if (e["id"].str() == id) return &e["values"];
    return nullptr;
}

bool Pack::filter_transmission(const json::Value& v, std::vector<double>& t, std::string& error) {
    const std::string kind = v["kind"].str();
    const bool has_edge = v["edgeNm"].is_number();
    const double edge = v["edgeNm"].num();
    double kante = 0.0;  // edge filter for black-and-white: edge position in nm
    if (kind == "gelb") kante = 495.0;
    else if (kind == "orange") kante = 545.0;
    else if (kind == "rot") kante = 595.0;
    else if (kind == "dunkelrot") kante = 630.0;
    constexpr double kRefK = 5500.0;
    t.assign(kNW, 0.0);
    if (kind == "kurve") {  // own curve: the values are in creative.json, on the grid of the pack
        const json::Value& curve = v["transmission"];
        if (curve.array.size() != size_t(kNW)) {
            error = "Filter kurve: transmission needs " + std::to_string(kNW) + " values";
            return false;
        }
        for (int i = 0; i < kNW; ++i) t[i] = std::clamp(curve[size_t(i)].num(), 0.0, 1.0);
        return true;
    }
    double peak = 0.0;
    for (int i = 0; i < kNW; ++i) {
        const double wl = 380.0 + 5.0 * i;
        double x;
        if (kante > 0.0) {
            x = 0.002 + (0.9 - 0.002) / (1.0 + std::exp(-(wl - (has_edge ? edge : kante)) / v["widthNm"].num(9.0)));
        } else if (kind == "gruen") {
            const double c = has_edge ? edge : 530.0;
            x = 0.02 + 0.68 * std::exp(-0.5 * std::pow((wl - c) / 42.0, 2)) + 0.12 / (1.0 + std::exp(-(wl - 690.0) / 12.0));
        } else if (kind == "blau") {
            const double c = has_edge ? edge : 450.0;
            x = 0.02 + 0.6 * std::exp(-0.5 * std::pow((wl - c) / 38.0, 2));
        } else if (kind == "neutral") {
            x = std::exp2(-v["stops"].num());
        } else if (kind == "konversion") {  // mired shift as the ratio of two Planck spectra
            const double lam = wl * 1e-9;
            const double t2 = 1.0 / (1.0 / kRefK + v["mired"].num() * 1e-6);
            x = std::expm1(1.4388e-2 / (lam * kRefK)) / std::expm1(1.4388e-2 / (lam * t2));
            peak = std::max(peak, x);
        } else {
            error = "Filter " + kind + " not in pack";
            return false;
        }
        t[i] = x;
    }
    for (double& x : t) x = std::clamp(kind == "konversion" ? 0.95 * x / peak : x, 0.0, 1.0);
    return true;
}

std::vector<double> Pack::illuminant_from_cct(double t) const {
    const Array& cmfs = need_array(basis_.arrays, "basis", "cmfs");
    std::vector<double> sd(kNW);
    if (t < 4500.0) {  // Planckian radiator (c₂ per ITS-90, like the lab)
        for (int i = 0; i < kNW; ++i) {
            const double lam = (380.0 + 5.0 * i) * 1e-9;
            sd[i] = 3.741771e-16 / std::pow(lam, 5) / std::expm1(1.4388e-2 / (lam * t));
        }
    } else {  // CIE daylight (CIE 15), M1 and M2 rounded to three digits
        const double x = t <= 7000.0 ? -4.6070e9 / (t * t * t) + 2.9678e6 / (t * t) + 0.09911e3 / t + 0.244063
                                     : -2.0064e9 / (t * t * t) + 1.9018e6 / (t * t) + 0.24748e3 / t + 0.237040;
        const double y = -3.000 * x * x + 2.870 * x - 0.275;
        const double m = 0.0241 + 0.2562 * x - 0.7341 * y;
        const double m1 = std::nearbyint((-1.3515 - 1.7703 * x + 5.9114 * y) / m * 1000.0) / 1000.0;
        const double m2 = std::nearbyint((0.0300 - 31.4424 * x + 30.0717 * y) / m * 1000.0) / 1000.0;
        const Array& s = need_array(basis_.arrays, "basis", "d_series");
        for (int i = 0; i < kNW; ++i) sd[i] = s.data[i] + m1 * s.data[kNW + i] + m2 * s.data[2 * kNW + i];
    }
    double y_sum = 0.0;
    for (int i = 0; i < kNW; ++i) {
        sd[i] = std::max(sd[i], 0.0);
        y_sum += sd[i] * cmfs.data[i * 3 + 1];
    }
    for (double& v : sd) v /= y_sum;
    return sd;
}

void put_table(PreviewTables& out, const std::string& name, std::vector<int> shape, const std::vector<double>& values) {
    Table t;
    t.shape = std::move(shape);
    t.data.resize(values.size());
    for (size_t i = 0; i < values.size(); ++i) t.data[i] = float_to_half(static_cast<float>(values[i]));
    out.tables[name] = std::move(t);
}

const Array& need_array(const std::map<std::string, Array>& arrays, const char* part, const char* name) {
    const auto it = arrays.find(name);
    if (it == arrays.end()) throw MissingArray(std::string(part) + " part: array " + name + " is missing");
    return it->second;
}

bool Pack::bake(const std::string& film, const std::string& output, double cct, PreviewTables& out, std::string& error,
                const BakeOptions& options) const {
    try {
        return bake_impl(film, output, cct, out, error, options);
    } catch (const MissingArray& e) {
        return error = e.what(), false;
    }
}

bool Pack::bake_impl(const std::string& film, const std::string& output, double cct, PreviewTables& out,
                     std::string& error, const BakeOptions& options) const {
    const double exposure_index = options.exposure_index, shutter_s = options.shutter_s;
    if (!(cct > 0.0 && std::isfinite(cct))) return error = "color temperature must be a positive finite number", false;
    Part f, o;
    if (!load_part(root_ + "/films/" + film, "film.json", f, error)) return false;
    if (options.adjusted() && !adjust_film(f, options, error)) return false;
    if (!load_part(root_ + "/outputs/" + output, "output.json", o, error)) return false;
    // Crossed (13 §5.2): own outputs and calibration, the lab measures the film as it is now
    const json::Value* pair = pairs_.find(film + "|" + output + (options.cross ? "|cross" : ""));
    if (!pair)
        return error = "no calibration for " + film + " × " + output + (options.cross ? " (crossed)" : ""), false;
    const json::Value* cross = options.cross ? creative_entry("process", "cross") : nullptr;
    if (options.cross && !cross) return error = "Cross processing not in pack", false;
    const json::Value& fi = f.info;
    const json::Value& oi = o.info;
    auto farr = [&](const char* n) -> const Array& { return need_array(f.arrays, "film", n); };
    auto oarr = [&](const char* n) -> const Array& { return need_array(o.arrays, "output", n); };

    out = PreviewTables{};
    out.format_version = 1;
    out.film = fi["ref"].str();
    out.output = oi["ref"].str();
    out.status = "original";
    out.width_px = 1440;
    out.height_px = 1080;
    out.um_per_px = static_cast<float>(fi["grain"]["umPerPx"].num(25.0));

    // --- A: weights under the scene light, model grid from the base -------------------------------------
    const std::vector<double> ill = illuminant_from_cct(cct);
    {  // white of the scene light (Y = 1, illuminant_from_cct already normalizes to Y)
        const Array& cmfs = need_array(basis_.arrays, "basis", "cmfs");
        double xyz[3] = {0, 0, 0};
        for (int i = 0; i < kNW; ++i)
            for (int k = 0; k < 3; ++k) xyz[k] += ill[i] * cmfs.data[i * 3 + k];
        for (int k = 0; k < 3; ++k) out.scene_white_xyz[size_t(k)] = static_cast<float>(xyz[k] / xyz[1]);
    }
    const Array& resp = farr("layer_response");  // (81, 3)
    // Lab compensation of warm light casts (lab film_exposure.light_correction): white exposes the layers in the
    // ratio r = H/H_green; if blue is weaker than red, r^−share is applied, cooler casts stay.
    double corr[3] = {1.0, 1.0, 1.0};
    double white_layers[3] = {0, 0, 0};  // white per layer after the lab compensation (light cast in scanLook)
    {
        double g[3] = {0, 0, 0};
        for (int i = 0; i < kNW; ++i)
            for (int k = 0; k < 3; ++k) g[k] += ill[i] * resp.data[i * 3 + k];
        const double amount = fi["lightCorrection"].num(0.0);
        if (amount > 0.0 && g[2] / g[1] < g[0] / g[1])
            for (int k = 0; k < 3; ++k) corr[k] = std::pow(g[k] / g[1], -amount);
        for (int k = 0; k < 3; ++k) white_layers[k] = g[k] * corr[k];
    }
    std::vector<double> w(kNW * 3);
    for (int i = 0; i < kNW; ++i)
        for (int k = 0; k < 3; ++k) w[i * 3 + k] = ill[i] * resp.data[i * 3 + k] * corr[k];
    // Attachment filters (13 §3.2): transmission into the weights, filter factor as when measuring through the filter
    auto mean_sum = [&] {
        double s = 0.0;
        for (double x : w) s += x;
        return s / 3.0;
    };
    for (const std::string& fid : options.filters) {
        const json::Value* fv = creative_entry("filters", fid);
        if (!fv) return error = "Filter " + fid + " not in pack", false;
        std::vector<double> t;
        if (!filter_transmission(*fv, t, error)) return false;
        const double plain = mean_sum();
        for (int i = 0; i < kNW; ++i)
            for (int k = 0; k < 3; ++k) w[i * 3 + k] *= t[i];
        if ((*fv)["compensate"].flag(true)) {
            const double f = plain / std::max(mean_sum(), 1e-12);
            for (double& x : w) x *= f;
        }
    }
    out.layer_weights.assign(w.begin(), w.end());  // lateral CA (docs/33 §3.1)
    const Array& coeffs = need_array(basis_.arrays, "basis", "a_coeffs");  // (3, 33, 33, 33, 3)
    const Array& scale = need_array(basis_.arrays, "basis", "a_scale");
    const size_t points = scale.count();
    double lnorm[kNW], lnorm2[kNW];
    for (int i = 0; i < kNW; ++i) {
        lnorm[i] = (5.0 * i) / 400.0;
        lnorm2[i] = lnorm[i] * lnorm[i];
    }
    auto bake_a = [&](const std::vector<double>& wts) {
        std::vector<double> lut(points * 4, 0.0);
        develop::parallel_elements(points, kBakeBlock, [&](size_t p0, size_t p1) {
            for (size_t p = p0; p < p1; ++p) {
                const double c0 = coeffs.data[p * 3], c1 = coeffs.data[p * 3 + 1], c2 = coeffs.data[p * 3 + 2];
                double h[3] = {0, 0, 0};
                for (int i = 0; i < kNW; ++i) {
                    const double u = c0 * lnorm2[i] + c1 * lnorm[i] + c2;
                    const double r = 0.5 + u / (2.0 * std::sqrt(1.0 + u * u));
                    h[0] += r * wts[i * 3];
                    h[1] += r * wts[i * 3 + 1];
                    h[2] += r * wts[i * 3 + 2];
                }
                for (int k = 0; k < 3; ++k) lut[p * 4 + k] = std::log(std::max(h[k] * scale.data[p], 1e-30));
            }
        });
        return lut;
    };
    std::vector<int> a_shape = coeffs.shape;
    a_shape.back() = 4;
    put_table(out, "a_lut", a_shape, bake_a(w));
    const Array& reach = need_array(basis_.arrays, "basis", "a_reach");
    put_table(out, "a_reach", reach.shape, reach.data);

    const Array& cmfs = need_array(basis_.arrays, "basis", "cmfs");
    std::array<double, 3> src_white{};
    for (int i = 0; i < kNW; ++i)
        for (int k = 0; k < 3; ++k) src_white[k] += ill[i] * cmfs.data[i * 3 + k];
    const auto dst_white = vec<3>(basis_.info["d65White"]);
    const auto lms_src = mul(kCat16, src_white), lms_dst = mul(kCat16, dst_white);
    Mat3 diag{};
    for (int k = 0; k < 3; ++k) diag[k][k] = lms_dst[k] / lms_src[k];
    const Mat3 cat = mul(mul(inverse(kCat16), diag), kCat16);
    const Mat3 xyz_to_rgb = inverse(mat3(basis_.info["modelRgbToXyz"]));
    const Mat3 scene_to_rgb = mul(xyz_to_rgb, cat);
    for (int r = 0; r < 3; ++r)
        for (int c = 0; c < 3; ++c) {
            out.scene_to_model_rgb[r * 3 + c] = static_cast<float>(scene_to_rgb[r][c]);
            out.camera_to_model_rgb[r * 3 + c] = static_cast<float>(xyz_to_rgb[r][c]);
        }
    out.has_camera_to_model = true;
    out.s_min = static_cast<float>(basis_.info["sMin"].num());
    const double iso = fi["iso"].num(), ei = exposure_index > 0 ? exposure_index : iso;
    const double h_white = std::pow(10.0, fi["log10HMidBox"].num()) * (iso / ei) / 0.18;
    out.h_white = static_cast<float>(h_white);

    // --- Creative blocks (docs/13 §7) -----------------------------------------------------------------
    // Each block is a variant of a module with bake (module_bake.h): resolve_selection chooses the modules and
    // checks blocks and values, bake_modules bakes them at the three bake sites
    const ModuleBakeTable bake_table = generated_bake_table();
    std::vector<ModuleSelection> selection;
    if (!resolve_selection(creative_, options, selection, error, bake_table)) return false;
    auto layer_light = [&](double light_cct) {  // layer exposure under an illuminant (reference light = 1)
        const auto light = illuminant_from_cct(light_cct);
        std::array<double, 3> l{};
        for (int i = 0; i < kNW; ++i)
            for (int k = 0; k < 3; ++k) l[k] += light[i] * resp.data[i * 3 + k];
        return l;
    };
    const double h_mid_box = std::pow(10.0, fi["log10HMidBox"].num());
    const std::string kind = oi["kind"].str();  // kind of the output: modules (BakeContext) and table B
    const BakeContext bake_ctx{fi, &oi, pair, kind, out.width_px, out.height_px, out.um_per_px, h_white, h_mid_box,
                               options.f_number, shutter_s, w, a_shape, bake_a, layer_light,
                               [&](const char* n) -> const Array& { return need_array(basis_.arrays, "basis", n); }, oarr, out};
    if (!bake_modules(BakeSite::Exposure, bake_ctx, selection, out, error, bake_table)) return false;

    // --- Reciprocity, gradation; halation, adjacency effects, grain at the film site -----------------------
    if (const auto* rc = fi.find("reciprocity")) {
        out.has_reciprocity = true;
        out.recip_amount = static_cast<float>((*rc)["amount"].num());
        const double t_s = (*rc)["exposureTimeS"].num(0.0);
        out.recip_time_s = static_cast<float>(t_s != 0.0 ? t_s : shutter_s);
        out.recip_ref_s = static_cast<float>((*rc)["referenceTimeS"].num());
        out.recip_log_e_range = {static_cast<float>((*rc)["logERange"][0].num()), static_cast<float>((*rc)["logERange"][1].num())};
        put_table(out, "recip", farr("recip").shape, farr("recip").data);
    }
    if (!read_film_defaults(fi, film, out.setting_defaults, error)) return false;
    const json::Value& dv = fi["develop"];
    Array curves = farr("d_curves");
    if (cross)  // a'(H) = a_max + a_min − a(H)
        for (int k = 0; k < 3; ++k)
            for (int i = 0; i < kND; ++i) {
                double& d = curves.data[size_t(k) * kND + i];
                d = dv["dmax"][size_t(k)].num() + dv["fog"][size_t(k)].num() - d;
            }
    put_table(out, "d_curves", curves.shape, curves.data);
    out.push = static_cast<float>(dv["push"].num());
    out.contrast = static_cast<float>(dv["contrast"].num(1.0));
    for (size_t k = 0; k < 3; ++k) {
        out.fog[k] = static_cast<float>(dv["fog"][k].num());
        out.dmax[k] = static_cast<float>(dv["dmax"][k].num());
        out.d_range[k] = {static_cast<float>(dv["range"][k][0].num()), static_cast<float>(dv["range"][k][1].num())};
    }
    for (const auto& row : dv["pushTable"].array) {
        std::array<float, 10> r{};
        for (size_t j = 0; j < 10; ++j) r[j] = static_cast<float>(row[j].num());
        out.push_table.push_back(r);
    }
    // Film site: also halation, adjacency effects and grain (not selectable, on every bake from film.json, Plan 5b)
    if (!bake_modules(BakeSite::Film, bake_ctx, selection, out, error, bake_table)) return false;
    // Aging (13 §5.3): acts like push as a shift, contrast factor and fog per layer
    std::array<double, 3> a_shift{}, a_gain{1.0, 1.0, 1.0}, a_fog{};
    if (!options.aging.empty()) {
        const json::Value* av = creative_entry("aging", options.aging);
        if (!av) return error = "Aging " + options.aging + " not in pack", false;
        const json::Value& v = *av;
        const json::Value& c = creative_["constants"];
        const double temp = c["storageC"][v["storage"].str()].num(20.0) + 273.15;
        const double arrhenius = std::exp(-v["activationKJ"].num() / c["gasR"].num() * (1.0 / temp - 1.0 / 293.15));
        const char* layers[3] = {"red", "green", "blue"};
        const bool reversal = dv["reversal"].flag() != options.cross;  // crossed: process direction reversed
        for (int k = 0; k < 3; ++k) {
            const double rate = v["fogRate"][layers[k]].num() * arrhenius +
                                v["radiationRate"].num() * v["radiation"].num() * fi["iso"].num() / 400.0;
            const double df = rate * v["years"].num();
            const double speed = v["speedLossPerD"].num(), closs = v["contrastLossPerD"].num();
            if (reversal) {
                const double span = std::max(dv["dmax"][size_t(k)].num() - dv["fog"][size_t(k)].num(), 0.1);
                a_shift[k] = 0.5 * speed * df;
                a_gain[k] = std::clamp(1.0 - df / span - closs * df, 0.2, 1.0);
            } else {
                a_shift[k] = -speed * df;
                a_gain[k] = std::clamp(1.0 - closs * df, 0.2, 1.0);
                a_fog[k] = df;
            }
        }
        out.status = "estimate";
    }
    if (cross) {  // activity of the foreign process (slope) and additional fog
        const char* layers[3] = {"red", "green", "blue"};
        for (int k = 0; k < 3; ++k) {
            a_gain[k] *= (*cross)["activity"].num(1.0);
            a_fog[k] += (*cross)["fog"][layers[k]].num();
        }
        out.status = "estimate";
    }
    for (int k = 0; k < 3; ++k) {
        out.mod_shift[k] = static_cast<float>(a_shift[k]);
        out.mod_gain[k] = static_cast<float>(a_gain[k]);
        out.mod_fog[k] = static_cast<float>(a_fog[k]);
    }

    // Axes of B: current setting up to push +1 and contrast +10% (like preview.bake)
    std::array<double, 3> amax{};
    const double push0 = dv["push"].num(), con0 = dv["contrast"].num(1.0);
    const double push_max = dv["pushTable"][dv["pushTable"].size() - 1][0].num();
    for (double push : {push0, std::min(push0 + 1.0, push_max)}) {
        std::array<float, 3> shift{}, gain{}, dfog{};  // including aging (mod_*)
        push_values(out, static_cast<float>(push), shift, gain, dfog);
        for (int k = 0; k < 3; ++k) {
            double top = -1e30;
            for (int i = 0; i < kND; ++i) top = std::max(top, curves.data[k * kND + i]);
            const double fog = dv["fog"][size_t(k)].num();
            amax[k] = std::max(amax[k], fog + dfog[k] + (top - fog) * gain[k] * con0 * 1.1);
        }
    }
    if (const auto* g = fi.find("grain")) {  // axis of B: room for the grain up to D-max of all layers
        const auto all = (*g)["allDensityMax"].numbers();
        for (int k = 0; k < 3 && k < static_cast<int>(all.size()); ++k) amax[k] = std::max(amax[k], all[size_t(k)] * 1.02);
    }
    for (int k = 0; k < 3; ++k) out.amount_max[k] = static_cast<float>(amax[k]);

    // --- B: dye amounts → output -------------------------------------------------------------------
    // Film without dyes (Standard, docs/45) works only with the neutral output
    if (kind != "neutral" && (!f.arrays.count("dyes") || !f.arrays.count("base")))
        return error = "Film " + film + " has no dyes for " + output, false;
    static const Array kNone;
    const Array& dyes = kind == "neutral" ? kNone : farr("dyes");
    const Array& base = kind == "neutral" ? kNone : farr("base");
    const int nb3 = kNB * kNB * kNB;
    std::vector<double> b_lut(static_cast<size_t>(nb3) * 4, 0.0);
    // Grid points of B are independent: each block gets its own transmission buffer t
    auto for_points = [&](const std::function<void(int, double*)>& fn) {
        develop::parallel_elements(size_t(nb3), kBakeBlock, [&](size_t p0, size_t p1) {
            double t[kNW];
            for (size_t p = p0; p < p1; ++p) fn(int(p), t);
        });
    };
    auto transmit = [&](const std::array<double, 3>& a, const Array& d, const Array& b0, double* t) {
        for (int i = 0; i < kNW; ++i)
            t[i] = std::pow(10.0, -(a[0] * d.data[i] + a[1] * d.data[kNW + i] + a[2] * d.data[2 * kNW + i] + b0.data[i]));
    };
    if (kind == "neutral") {  // Film "Standard" (docs/45): inversion as a 1D table, B stays empty
        const json::Value* nf = fi.find("neutral");
        if (!nf || options.cross)
            return error = "neutral output only for films with standard spectral values, not crossed", false;
        out.kind = OutputKind::Neutral;
        const auto white = vec<3>((*nf)["xyzWhite"]);
        // layer k times XYZ white of the reference light = XYZ of the scene; CAT16 to D65 (cat as for A), then sRGB
        const Mat3 to_rgb = mul(kSrgbFromXyz, cat);
        for (int r = 0; r < 3; ++r)
            for (int c = 0; c < 3; ++c) out.neutral_to_rgb[size_t(r * 3 + c)] = static_cast<float>(to_rgb[r][c] * white[c]);
        put_table(out, "neutral_curves", {3, kND},
                  neutral_rel_table(farr("d_curves"), dv["range"], fi["log10HMidBox"].num(), amax));
        const json::Value& nv = oi["neutral"];
        out.brightness_ev = static_cast<float>(nv["brightnessEv"].num());
        out.neutral_mid_grey = static_cast<float>(nv["midGrey"].num(0.18));
        out.neutral_contrast = static_cast<float>(nv["toneContrast"].num(1.0));
        out.hue_keep = static_cast<float>(nv["hueKeep"].num(1.0));
    } else if (kind == "scan") {
        out.kind = OutputKind::Scan;
        const Array& r = oarr("response");  // (3, 81)
        const auto dgray = vec<3>((*pair)["dGray"]), gamma = vec<3>((*pair)["gamma"]);
        // Saturation of the lab character (scanLook, like lab scan.invert): e' = M·e, gray stays gray
        const json::Value* em = pair->find("eMatrix");
        const Mat3 look = em ? mat3(*em) : Mat3{};
        // Do not amplify the light cast of the scene light with the scanLook (contrast · saturation), like lab
        // scan.look_cast_delta: Δ = k·c − contrast·E·c, c = colored part of log10(white per layer), cool casts only,
        // Δ brightness-neutral
        std::array<double, 3> cast_delta{};
        {
            const json::Value* lc = pair->find("lookContrast");
            const double contrast = lc ? lc->num(1.0) : 1.0;
            const Mat3 e_look = em ? look : Mat3{{{1, 0, 0}, {0, 1, 0}, {0, 0, 1}}};
            std::array<double, 3> c{};
            for (int k = 0; k < 3; ++k) c[size_t(k)] = std::log10(std::max(white_layers[k], 1e-12));
            const double mean = kLookWeights[0] * c[0] + kLookWeights[1] * c[1] + kLookWeights[2] * c[2];
            for (auto& x : c) x -= mean;
            if (c[2] > c[0]) {  // only cool casts; warm ones stay amplified as before (like the lab compensation)
                const auto ec = mul(e_look, c);
                for (size_t k = 0; k < 3; ++k) cast_delta[k] = kScanCastKeep * c[k] - contrast * ec[k];
                const double luma = kCastLuma[0] * cast_delta[0] + kCastLuma[1] * cast_delta[1] + kCastLuma[2] * cast_delta[2];
                for (auto& x : cast_delta) x -= luma;  // brightness stays
            }
        }
        for_points([&](int p, double* t) {
            transmit(grid_point(p, amax), dyes, base, t);
            for (int c = 0; c < 3; ++c) {
                double s = 0;
                for (int i = 0; i < kNW; ++i) s += t[i] * r.data[c * kNW + i];
                b_lut[size_t(p) * 4 + c] = (-std::log10(std::max(s, 1e-12)) - dgray[c]) / gamma[c];
            }
            if (em) {
                double* e = &b_lut[size_t(p) * 4];
                const auto m = mul(look, std::array<double, 3>{e[0], e[1], e[2]});
                for (int c = 0; c < 3; ++c) e[c] = m[c];
            }
            for (int c = 0; c < 3; ++c) b_lut[size_t(p) * 4 + c] += cast_delta[size_t(c)];
        });
        const json::Value& s = oi["scan"];
        for (size_t k = 0; k < 3; ++k) {
            out.scan_gamma[k] = static_cast<float>(gamma[k]);
            out.filtration_cc[k] = static_cast<float>(s["filtrationCC"][k].num());
        }
        out.brightness_ev = static_cast<float>(s["brightnessEv"].num());
        out.black_density = static_cast<float>(s["blackDensity"].num());
        out.curve_k = static_cast<float>(s["k"].num());
        out.curve_e0 = static_cast<float>(s["e0"].num());
        out.hue_keep = static_cast<float>(s["hueKeep"].num(1.0));
        out.hue_spread = em ? static_cast<float>(std::max(look[0][0] - look[1][0], 1.0)) : 1.0f;
    } else if (kind == "projection" || kind == "print") {
        const Array& vw = oarr("view_weights");  // (81, 3)
        const Mat3 to_rgb = mat3((*pair)["toRgb"]);
        auto view = [&](const double* t, double* dst) {
            std::array<double, 3> xyz{};
            for (int i = 0; i < kNW; ++i)
                for (int k = 0; k < 3; ++k) xyz[k] += t[i] * vw.data[i * 3 + k];
            const auto rgb = mul(to_rgb, xyz);
            for (int c = 0; c < 3; ++c) dst[c] = rgb[c];
        };
        out.brightness_ev = static_cast<float>(oi["projection"]["brightnessEv"].num());
        out.flare = static_cast<float>(oi["projection"]["flare"].num());
        if (kind == "projection") {
            out.kind = OutputKind::Projection;
            for_points([&](int p, double* t) {
                transmit(grid_point(p, amax), dyes, base, t);
                view(t, &b_lut[size_t(p) * 4]);
            });
        } else {
            out.kind = OutputKind::Print;
            const Array& pw = oarr("print_w");  // (81, 3)
            const auto offset = vec<3>((*pair)["printOffset"]);
            for_points([&](int p, double* t) {
                transmit(grid_point(p, amax), dyes, base, t);
                for (int k = 0; k < 3; ++k) {
                    double e = 0;
                    for (int i = 0; i < kNW; ++i) e += t[i] * pw.data[i * 3 + k];
                    b_lut[size_t(p) * 4 + k] = std::log10(std::max(e, 1e-12)) + offset[k];
                }
            });
            const Array& pc = oarr("print_curves");
            put_table(out, "print_curves", pc.shape, pc.data);
            std::array<double, 3> pmax{};
            for (int k = 0; k < 3; ++k) {
                double top = -1e30;
                for (int i = 0; i < kND; ++i) top = std::max(top, pc.data[k * kND + i]);
                pmax[k] = top * 1.02;
                out.print_amount_max[k] = static_cast<float>(pmax[k]);
                out.printer_points[k] = static_cast<float>(oi["print"]["printerPoints"][size_t(k)].num());
                out.print_log_e_range[k] = {static_cast<float>(oi["print"]["range"][size_t(k)][0].num()),
                                            static_cast<float>(oi["print"]["range"][size_t(k)][1].num())};
            }
            // Color print (color print process): remission with surface reflection r · (1 − s) + s, like nlg.op.reflection
            const json::Value* refl = oi.find("reflection");
            const double r_surface = refl ? (*refl)["rSurface"].num() : 0.0;
            std::vector<double> c_lut(static_cast<size_t>(nb3) * 4, 0.0);
            const Array& print_dyes = oarr("print_dyes");
            const Array& print_base = oarr("print_base");
            for_points([&](int p, double* t) {
                transmit(grid_point(p, pmax), print_dyes, print_base, t);
                if (refl)
                    for (int i = 0; i < kNW; ++i) t[i] = t[i] * (1.0 - r_surface) + r_surface;
                view(t, &c_lut[size_t(p) * 4]);
            });
            put_table(out, "c_lut", {kNB, kNB, kNB, 4}, c_lut);
        }
    } else if (kind == "paper") {
        out.kind = OutputKind::Paper;
        const json::Value& p = oi["paper"];
        const double q = p["q"].num(1.0);
        const Array& kern = oarr("kernels");  // (81, 4)
        for_points([&](int pt, double* t) {
            transmit(grid_point(pt, amax), dyes, base, t);
            if (q != 1.0)
                for (int i = 0; i < kNW; ++i) t[i] = std::pow(t[i], q);
            for (int k = 0; k < 4; ++k) {
                double e = 0;
                for (int i = 0; i < kNW; ++i) e += t[i] * kern.data[i * 4 + k];
                b_lut[size_t(pt) * 4 + k] = std::log10(std::max(e, 1e-12));
            }
        });
        const double dm = p["dmax"].num(), rs = p["rSurface"].num();
        // (3, 81): silver, toning, tint of the paper white; without toning only the silver acts (toning: modules/toning)
        const Array& pd = oarr("paper_dyes");
        const Array& pb = oarr("paper_base");
        const Array& vw = oarr("view_weights");
        const Mat3 to_rgb = mat3(p["toRgb"]);
        std::vector<double> pv(3 * kND);
        for (int j = 0; j < kND; ++j) {
            const double d = dm * 1.05 * j / (kND - 1);
            const std::array<double, 3> comp{d, 0.0, 0.0};
            std::array<double, 3> xyz{};
            for (int i = 0; i < kNW; ++i) {
                const double dens = comp[0] * pd.data[i] + comp[1] * pd.data[size_t(kNW) + i] +
                                    comp[2] * pd.data[size_t(2 * kNW) + i];
                const double r = std::pow(10.0, -(dens + pb.data[i])) * (1.0 - rs) + rs;
                for (int k = 0; k < 3; ++k) xyz[k] += r * vw.data[i * 3 + k];
            }
            const auto rgb = mul(to_rgb, xyz);
            for (int c = 0; c < 3; ++c) pv[size_t(c) * kND + j] = rgb[c];
        }
        put_table(out, "paper_view", {3, kND}, pv);
        if (p["split"].flag()) {
            out.paper_times = {static_cast<float>(std::exp2(p["softEv"].num())), static_cast<float>(std::exp2(p["hardEv"].num()))};
        } else {
            const double w5 = (p["grade"].num() + 1.0) / 6.0;
            out.paper_times = {static_cast<float>(1.0 - w5), static_cast<float>(w5)};
        }
        out.paper_auto_scale = static_cast<float>((*pair)["autoScale"].num(1.0));
        out.paper_exposure_ev = static_cast<float>(p["exposureEv"].num());
        out.paper_gamma_hard = static_cast<float>(p["gammaHard"].num());
        out.paper_gamma_soft = static_cast<float>(p["gammaSoft"].num());
        out.paper_dmax = static_cast<float>(dm);
        out.paper_density_max = static_cast<float>(dm * 1.05);
        out.brightness_ev = static_cast<float>(p["brightnessEv"].num());
    } else {
        return error = "unknown output " + kind, false;
    }
    // Toning and Sabattier on paper check the black-and-white paper themselves (bake_from_pack_toning, _sabattier_paper)
    if (!bake_modules(BakeSite::Output, bake_ctx, selection, out, error, bake_table)) return false;
    put_table(out, "b_lut", {kNB, kNB, kNB, 4}, b_lut);
    return true;
}

}  // namespace nlg::preview
