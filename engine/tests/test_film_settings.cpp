// Field table of the controls (film/film_settings_fields.h): order from the modules, C struct, JNI array and
// preview::FilmSettings fit together; every control is reachable via its qualified name.
#include <algorithm>
#include <cstring>
#include <iterator>
#include <limits>
#include <string>
#include <vector>

#include "film/film_settings_convert.h"
#include "film/module.h"
#include "nlg_test.h"

using namespace nlg::core;

namespace {

// Values that represent 1 − x exactly (multiples of 1/64), different per index
float probe(int i) { return float(i + 1) / 64.0f; }

std::string_view module_of(std::string_view qualified) { return qualified.substr(0, qualified.find('.')); }

// Index of the module in module_table() (pipeline order) or −1
int module_index(std::string_view id) {
    int n = 0;
    const nlg::preview::ModuleInfo* t = nlg::preview::module_table(&n);
    for (int i = 0; i < n; ++i)
        if (id == t[i].id) return i;
    return -1;
}

}  // namespace

TEST(film_settings_table_follows_modules) {
    // First module core, then the modules in pipeline order; the controls of a module are together
    CHECK(kFilmSettingCount == NLG_FILM_SETTING_COUNT && nlg_film_setting_count() == kFilmSettingCount);
    CHECK(module_of(kFilmSettingQualified[0]) == "core");
    int last = -1;
    bool past_core = false;
    for (int i = 0; i < kFilmSettingCount; ++i) {
        const std::string q(kFilmSettingQualified[i]);
        const std::string_view id = module_of(kFilmSettingQualified[i]);
        if (id == "core") {
            CHECK_MSG(!past_core, q);
            continue;
        }
        past_core = true;
        const int m = module_index(id);
        CHECK_MSG(m >= 0 && m >= last, q);
        if (m != last) {  // new module: must not have occurred before
            for (int j = 0; j < i; ++j) CHECK_MSG(module_of(kFilmSettingQualified[j]) != id, q);
        }
        last = m;
    }
    // C API: same names in the same order, NULL outside
    for (int i = 0; i < kFilmSettingCount; ++i) {
        const char* name = nlg_film_setting_name(i);
        CHECK_MSG(name != nullptr && kFilmSettingQualified[i] == name, std::to_string(i));
    }
    CHECK(nlg_film_setting_name(-1) == nullptr && nlg_film_setting_name(kFilmSettingCount) == nullptr);
}

TEST(film_settings_by_name_round_trip) {
    // Per name its own value via the qualified index into the array, unpacked into the C struct, transferred to FilmSettings;
    // set_module_param with the same name and value on the defaults yields the same field.
    float v[kFilmSettingCount];
    std::copy(std::begin(kFilmSettingDefaults), std::end(kFilmSettingDefaults), v);
    for (int k = 0; k < kFilmSettingCount; ++k) {
        const int i = film_setting_index_qualified(kFilmSettingQualified[k]);
        CHECK_MSG(i == k, std::string(kFilmSettingQualified[k]));
        v[i] = probe(k);
    }
    nlg_film_settings c{};
    unpack_settings(v, c);
    const nlg::preview::FilmSettings all = to_settings(c);
    float back[kFilmSettingCount];
    pack_settings(from_settings(all), back);
    for (int k = 0; k < kFilmSettingCount; ++k) {
        const std::string q(kFilmSettingQualified[k]);
        CHECK_MSG(back[k] == probe(k), q);
        nlg::preview::FilmSettings one;
        CHECK_MSG(nlg::preview::set_module_param(one, kFilmSettingQualified[k], probe(k)), q);
        float w[kFilmSettingCount];
        pack_settings(from_settings(one), w);
        for (int j = 0; j < kFilmSettingCount; ++j)
            CHECK_MSG(w[j] == (j == k ? back[k] : kFilmSettingDefaults[j]), q + " → " + std::string(kFilmSettingQualified[j]));
    }
    CHECK(all.strength == probe(film_setting_index_qualified("core.strength")));
    CHECK(c.neutral == 1.0f - all.strength);
}

TEST(film_settings_round_trip_all_fields) {
    float v[kFilmSettingCount];
    for (int i = 0; i < kFilmSettingCount; ++i) v[i] = probe(i);
    nlg_film_settings c{};
    unpack_settings(v, c);
    // C → FilmSettings → C: all fields equal
    const nlg_film_settings back = from_settings(to_settings(c));
    CHECK(std::memcmp(&c, &back, sizeof(c)) == 0);
    // FilmSettings → C → FilmSettings: compared via the array
    nlg::preview::FilmSettings f = to_settings(c);
    nlg::preview::FilmSettings g;
    apply_settings(from_settings(f), g);
    float vf[kFilmSettingCount], vg[kFilmSettingCount];
    pack_settings(from_settings(f), vf);
    pack_settings(from_settings(g), vg);
    for (int i = 0; i < kFilmSettingCount; ++i) CHECK_MSG(vf[i] == vg[i] && vf[i] == probe(i), std::to_string(i));
    const int strength = film_setting_index_qualified("core.strength");
    CHECK(f.strength == probe(strength) && c.neutral == 1.0f - probe(strength));
}

TEST(film_settings_defaults_and_names) {
    // Defaults of the table = preview::FilmSettings{}
    float v[kFilmSettingCount];
    pack_settings(from_settings(nlg::preview::FilmSettings{}), v);
    for (int i = 0; i < kFilmSettingCount; ++i) CHECK_MSG(v[i] == kFilmSettingDefaults[i], std::string(kFilmSettingNames[i]));
    // Every qualified name sets exactly its control (factory settings from film.json "defaults"), the old one does not
    for (int i = 0; i < kFilmSettingCount; ++i) {
        nlg::preview::FilmSettings s;
        CHECK(set_setting(s, kFilmSettingQualified[i], -7.0f));
        pack_settings(from_settings(s), v);
        for (int j = 0; j < kFilmSettingCount; ++j)
            CHECK_MSG(v[j] == (j == i ? -7.0f : kFilmSettingDefaults[j]), std::string(kFilmSettingQualified[i]));
        CHECK_MSG(kFilmSettingNames[i] == kFilmSettingQualified[i] || !set_setting(s, kFilmSettingNames[i], 1.0f),
                  std::string(kFilmSettingNames[i]));
    }
    nlg::preview::FilmSettings s;
    CHECK(!set_setting(s, "gibtsnicht", 1.0f) && film_setting_index_qualified("gibtsnicht") == -1);
}

TEST(film_settings_qualified_names) {
    // Qualified names <module>.<control> (recipe format 3): unique, same index as the Kotlin name
    for (int i = 0; i < kFilmSettingCount; ++i) {
        CHECK_MSG(film_setting_index_qualified(kFilmSettingQualified[i]) == i, std::string(kFilmSettingQualified[i]));
        CHECK_MSG(kFilmSettingQualified[i].find('.') != std::string_view::npos, std::string(kFilmSettingQualified[i]));
        for (int j = i + 1; j < kFilmSettingCount; ++j)
            CHECK_MSG(kFilmSettingQualified[i] != kFilmSettingQualified[j], std::string(kFilmSettingQualified[i]));
    }
    auto name_index = [](std::string_view name) {
        for (int i = 0; i < kFilmSettingCount; ++i)
            if (kFilmSettingNames[i] == name) return i;
        return -1;
    };
    CHECK(film_setting_index_qualified("vignette.ev") == name_index("vignetteEv"));
    CHECK(film_setting_index_qualified("core.strength") == name_index("strength"));
    CHECK(film_setting_index_qualified("core.filtration_cc_1") == name_index("filtrationCc[1]"));
    CHECK(film_setting_index_qualified("vignetteEv") == -1);  // Kotlin names do not apply
}

// MOD-15: a NaN control (e.g. from a broken recipe) leaves vignette and lateral CA off instead of switching them on
// with NaN uniforms.
TEST(module_pack_nan_control_stays_off) {
    using namespace nlg::preview;
    int count = 0;
    const ModuleInfo* mods = module_table(&count);
    std::vector<ModuleCache> caches(static_cast<size_t>(kModuleCount));
    const ModuleFrame frame{1.0f, 1.0f, false, 4.0f, nullptr, nullptr, nullptr, caches.data()};
    FilmSettings s;
    s.vignette_ev = std::numeric_limits<float>::quiet_NaN();
    s.lateral_ca = std::numeric_limits<float>::quiet_NaN();
    int seen = 0;
    for (int i = 0; i < count; ++i) {
        const std::string id = mods[i].id;
        if (id != "vignette" && id != "lateral_ca") continue;
        ++seen;
        std::vector<float> v(size_t(mods[i].ubo_count_vec4) * 4, -1.0f);
        mods[i].pack(s, frame, reinterpret_cast<float(*)[4]>(v.data()));
        CHECK_MSG(v[0] == 0.0f, id + ": on with a NaN control");
    }
    CHECK(seen == 2);
}
