#pragma once

// Conversion of the control values between the C interface (nlg_film_settings) and preview::FilmSettings, shared
// by developer and viewfinder, generated from the field table (film_settings_fields.h). "neutral" in the C struct is
// 1 − strength. Fields of FilmSettings that the C struct does not know (camera_input, encode_srgb, frame, um_per_px),
// apply_settings leaves unchanged.

#include <string_view>

#include "film/film_settings_fields.h"
#include "nlg/nlg.h"
#include "film/film_pass.h"

namespace nlg::core {

inline void apply_settings(const nlg_film_settings& s, preview::FilmSettings& o) {
#define NLG_FIELD_APPLY_(name, q, c, p, def, inv) o.p = settings_flip(s.c, inv);
    NLG_FILM_SETTINGS_FIELDS(NLG_FIELD_APPLY_)
#undef NLG_FIELD_APPLY_
}

// New FilmSettings: fields without a counterpart in the C struct keep their default values.
inline preview::FilmSettings to_settings(const nlg_film_settings& s) {
    preview::FilmSettings o;
    apply_settings(s, o);
    return o;
}

inline nlg_film_settings from_settings(const preview::FilmSettings& s) {
    nlg_film_settings o{};
#define NLG_FIELD_FROM_(name, q, c, p, def, inv) o.c = settings_flip(s.p, inv);
    NLG_FILM_SETTINGS_FIELDS(NLG_FIELD_FROM_)
#undef NLG_FIELD_FROM_
    return o;
}

// Set a control via its qualified name (<module>.<control>) from the table (factory settings from film.json
// "defaults"); the value counts as in FilmSettings (strength, not "neutral"). false for an unknown name.
inline bool set_setting(preview::FilmSettings& o, std::string_view key, float value) {
#define NLG_FIELD_SET_(name, q, c, p, def, inv) \
    if (key == q) {                             \
        o.p = value;                            \
        return true;                            \
    }
    NLG_FILM_SETTINGS_FIELDS(NLG_FIELD_SET_)
#undef NLG_FIELD_SET_
    return false;
}

}  // namespace nlg::core
