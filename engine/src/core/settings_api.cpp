// C interface of the control table (include/nlg/nlg.h): number and qualified names of the fields of nlg_film_settings.
#include "film/film_settings_fields.h"
#include "nlg/nlg.h"

int nlg_film_setting_count(void) { return nlg::core::kFilmSettingCount; }

const char* nlg_film_setting_name(int index) {
    if (index < 0 || index >= nlg::core::kFilmSettingCount) return nullptr;
    // The names are string literals of the table, hence null-terminated.
    return nlg::core::kFilmSettingQualified[index].data();
}
