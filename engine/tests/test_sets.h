// Shared test data of the film chain on the device: store, preview sets and creative blocks from the pack.
// Included by test_film_pass.cpp and test_golden.cpp; run_tests.sh uploads the data to kRoot.
#pragma once

#include "gen/module_parity_sets.h"

// Store of the test data on the device (run_tests.sh)
inline constexpr const char* kRoot = "/data/local/tmp/nlg_data/";
// Scan, print copy, slide, B&W paper, neutral output (film "Standard", docs/45)
inline constexpr const char* kSets[] = {"warm400", "cinemanight400", "teal100", "bwneutral400_baryt", "standard"};
// Creative blocks (docs/13 §7): the bake sets of the modules (module.yaml parity.sets), baked under pack_ref/<name>
// (loop over gen/module_parity_sets.tsv in run_tests.sh)
inline constexpr const auto& kCreativeSets = kModuleParitySets;

// Recipes /2 via the app's C++ baking (Plan 3 of the modular pipeline, task 1): film, output, light and
// adjustments ("adjust" as in the recipe) are baked by Pack::bake from the lab packs; the input comes from pack_ref/<input_set>.
// The first 22 cases correspond to the bake sets in modules/*/module.yaml (parity.sets; reference: golden group
// creative).
struct RecipeCase {
    const char* name;
    const char* film;
    const char* output;
    double cct;
    const char* adjust;  // JSON like recipe /2 "adjust"
    const char* input_set;
};
inline constexpr RecipeCase kRecipeCases[] = {
    {"warm400_verlauf", "warm400", "neutral", 5503, R"({"modules": ["verlauf2-weich"]})", "warm400_verlauf"},
    {"warm400_verlauf_tabak", "warm400", "neutral", 5503,
     R"({"modules": ["verlauf-tabak"], "moduleValues": {"graduated.angleDeg": 30}})", "warm400_verlauf_tabak"},
    {"warm400_verlauf_umgekehrt", "warm400", "neutral", 5503, R"({"modules": ["verlauf-umgekehrt"]})",
     "warm400_verlauf_umgekehrt"},
    {"warm400_rueckwand", "warm400", "neutral", 5503, R"({"modules": ["rueckwand"]})", "warm400_rueckwand"},
    {"cinemanight400_rueckwand", "cinemanight400", "cinema", 3200, R"({"modules": ["rueckwand"]})",
     "cinemanight400_rueckwand"},
    {"teal100_filmanfang", "teal100", "lighttable", 5503, R"({"modules": ["filmanfang"]})", "teal100_filmanfang"},
    {"warm400_balgen", "warm400", "neutral", 5503, R"({"modules": ["balgen"], "moduleValues": {"light-leak.seed": 7}})",
     "warm400_balgen"},
    {"warm400_rand", "warm400", "neutral", 5503, R"({"modules": ["rand-nachbelichten"]})", "warm400_rand"},
    {"cinemanight400_rand", "cinemanight400", "cinema", 3200, R"({"modules": ["rand-nachbelichten"]})",
     "cinemanight400_rand"},
    {"bwneutral400_himmel", "bwneutral400", "baryta-glossy", 5503, R"({"modules": ["himmel-nachbelichten"]})",
     "bwneutral400_himmel"},
    {"bwneutral400_selen", "bwneutral400", "baryta-glossy", 5503, R"({"modules": ["selen"]})", "bwneutral400_selen"},
    {"bwneutral400_sepia_teil", "bwneutral400", "baryta-glossy", 5503, R"({"modules": ["sepia-teil"]})",
     "bwneutral400_sepia_teil"},
    {"bwneutral400_eisenblau", "bwneutral400", "baryta-glossy", 5503, R"({"modules": ["eisenblau"]})",
     "bwneutral400_eisenblau"},
    {"warm400_sabattier", "warm400", "neutral", 5503,
     R"({"modules": ["sabattier-film"], "moduleValues": {"second-exposure.mackie": 0}})", "warm400_sabattier"},
    {"bwneutral400_sabattier_papier", "bwneutral400", "baryta-glossy", 5503,
     R"({"modules": ["sabattier-papier"], "moduleValues": {"second-exposure-paper.mackie": 0}})",
     "bwneutral400_sabattier_papier"},
    {"warm400_aura", "warm400", "neutral", 5503, R"({"modules": ["aura135"]})", "warm400_aura"},
    {"warm400_flou", "warm400", "neutral", 5503, R"({"modules": ["flou1-4"]})", "warm400_flou"},
    {"cinemanight400_patina", "cinemanight400", "cinema", 3200, R"({"modules": ["patina35"]})", "cinemanight400_patina"},
    {"warm400_sabattier_mackie", "warm400", "neutral", 5503, R"({"modules": ["sabattier-film"]})",
     "warm400_sabattier_mackie"},
    {"bwneutral400_sabattier_papier_mackie", "bwneutral400", "baryta-glossy", 5503, R"({"modules": ["sabattier-papier"]})",
     "bwneutral400_sabattier_papier_mackie"},
    {"warm400_doppel", "warm400", "neutral", 5503, R"({"modules": ["doppel"]})", "warm400_doppel"},
    {"cinemanight400_dreifach", "cinemanight400", "cinema", 3200,
     R"({"modules": ["dreifach"], "moduleValues": {"multi-exposure.intermittency": 0.2}})", "cinemanight400_dreifach"},
    // Adjustments and combinations, all on the input of warm400_verlauf
    {"adj_values", "warm400", "neutral", 5503,
     R"({"values": {"halation.radiusUm": 260, "halation.strength.red": 0.05, "adjacency.amount.green": 0.8, )"
     R"("grain.sizeFactor": 1.5}})",
     "warm400_verlauf"},
    {"adj_groups", "warm400", "neutral", 5503,
     R"({"groups": {"grain": "bwneutral400", "sharpness": "bwneutral400", "halation": "cinemanight400", )"
     R"("reciprocity": "teal100"}})",
     "warm400_verlauf"},
    {"adj_clamped", "warm400", "neutral", 5503, R"({"values": {"halation.radiusUm": 1e6, "adjacency.radiusUm.red": -5}})",
     "warm400_verlauf"},
    {"adj_two_modules", "warm400", "neutral", 5503,
     R"({"modules": ["verlauf2-weich", "rueckwand"], "moduleValues": {"graduated.angleDeg": 30, "light-leak.seed": 7}})",
     "warm400_verlauf"},
    {"adj_optics_two", "warm400", "neutral", 5503, R"({"modules": ["aura135", "patina35"]})", "warm400_verlauf"},
    {"adj_optics_two_reversed", "warm400", "neutral", 5503, R"({"modules": ["patina35", "aura135"]})", "warm400_verlauf"},
    {"adj_sabattier_both", "bwneutral400", "baryta-glossy", 5503, R"({"modules": ["sabattier-film", "sabattier-papier"]})",
     "warm400_verlauf"},
    {"adj_sabattier_both_reversed", "bwneutral400", "baryta-glossy", 5503,
     R"({"modules": ["sabattier-papier", "sabattier-film"]})", "warm400_verlauf"},
    {"adj_toning_dodge", "bwneutral400", "baryta-glossy", 5503, R"({"modules": ["selen", "himmel-nachbelichten"]})",
     "warm400_verlauf"},
    {"adj_extreme", "warm400", "neutral", 5503,
     R"({"modules": ["sabattier-film"], "moduleValues": {"second-exposure.strengthEv": 20}})", "warm400_verlauf"},
    // Fix round 1 after review: block values different from the defaults, two variants of the same kind and two strong
    // light sources in both orders. Input and output each as in the case without values (reference for the effect).
    // Texts (toning.toner, dodge-burn.edges) and brush strokes (dodge-burn.strokes) are also set by "moduleValues" since R46;
    // the golden cases stay with numbers, text and list are checked by test_pack.cpp (pack_module_values_*).
    {"adj_toning_values", "bwneutral400", "baryta-glossy", 5503,
     R"({"modules": ["selen"], "moduleValues": {"toning.strength": 1.0, "toning.bleach": 0.3}})", "bwneutral400_selen"},
    {"adj_toning_two_variants", "bwneutral400", "baryta-glossy", 5503, R"({"modules": ["selen", "sepia"]})",
     "bwneutral400_selen"},
    {"adj_toning_two_variants_reversed", "bwneutral400", "baryta-glossy", 5503, R"({"modules": ["sepia", "selen"]})",
     "bwneutral400_selen"},
    {"adj_dodge_values", "warm400", "neutral", 5503,
     R"({"modules": ["rand-nachbelichten"], "moduleValues": {"dodge-burn.edgeEv": -2.0, "dodge-burn.edgeWidthMm": 15}})",
     "warm400_rand"},
    {"adj_glow_values", "warm400", "neutral", 5503,
     R"({"modules": ["aura135"], "moduleValues": {"glow.amount": 0.5, "glow.radiusUm": 1200, "glow.fNumberRef": 1.4}, )"
     R"("fNumber": 4})",
     "warm400_aura"},
    {"adj_diffusion_veil_values", "warm400", "neutral", 5503,
     R"({"modules": ["flou1-4", "patina35"], "moduleValues": {"diffusion.strength": 0.5, "diffusion.radiusUm": 200, )"
     R"("diffusion.tail": 3.5, "diffusion.levels": 7, "diffusion.focalLengthMm": 85, "veil.amount": 0.15, )"
     R"("veil.radiusUm": 3000}})",
     "warm400_flou"},
    {"adj_optics_strong", "warm400", "neutral", 5503,
     R"({"modules": ["aura135", "patina35"], "moduleValues": {"glow.amount": 0.6, "glow.radiusUm": 1500, )"
     R"("veil.amount": 0.2, "veil.radiusUm": 3000}})",
     "warm400_aura"},
    {"adj_optics_strong_reversed", "warm400", "neutral", 5503,
     R"({"modules": ["patina35", "aura135"], "moduleValues": {"glow.amount": 0.6, "glow.radiusUm": 1500, )"
     R"("veil.amount": 0.2, "veil.radiusUm": 3000}})",
     "warm400_aura"},
};
static_assert(sizeof(kRecipeCases) / sizeof(kRecipeCases[0]) == 40, "40 recipe cases (22 creative sets, 18 adjustments)");
