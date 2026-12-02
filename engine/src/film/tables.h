// Preview tables from the lab (nlglab preview-export, docs/08 §8): manifest + fp16 tables.
// M2 loads the exported files; baking on the device follows and is checked against them (docs/12 §5).
#pragma once

#include <array>
#include <cstdint>
#include <map>
#include <string>
#include <utility>
#include <vector>

#include "film/gen/module_ids.h"

namespace nlg::preview {

enum class OutputKind { Scan, Projection, Print, Paper, Neutral };  // Neutral: film "Standard" (docs/45)

struct Table {
    std::vector<int> shape;       // as in the manifest, e.g. {3, 33, 33, 33, 4}
    std::vector<uint16_t> data;   // fp16, C order (last axis fastest)
    size_t count() const;
};

// Bake result of a module (module.yaml bake): selected and baked values (bake.out) from kBaked_<id>_<name>,
// kBakedSize_<id> floats; empty without a selection
struct ModuleBaked {
    bool selected = false;
    std::vector<float> values;
};

struct PreviewTables {
    int format_version = 0;
    std::string film, output, status;
    OutputKind kind = OutputKind::Scan;
    int width_px = 0, height_px = 0;
    float um_per_px = 0.0f;

    // A: scene → model RGB → ln H (model grid)
    std::array<float, 9> scene_to_model_rgb{};
    // Like above, but for a camera image that the image processor has already calibrated to D65 (viewfinder): without the
    // adaptation from the scene light to D65, otherwise the light would be compensated twice. Empty → scene_to_model_rgb.
    std::array<float, 9> camera_to_model_rgb{};
    bool has_camera_to_model = false;
    float s_min = 0.0f;
    // Light source × sensitivity (× filter) per layer, 380 … 780 nm in 5 nm (81 × 3); for the lateral CA
    std::vector<float> layer_weights;
    float h_white = 1.0f;
    // White of the scene light (XYZ, Y = 1), from the illuminant of the bake; neutral bloom (bloom_neutral). Without a pack
    // (tables from a folder) D65.
    std::array<float, 3> scene_white_xyz{0.95047f, 1.0f, 1.08883f};

    // Reciprocity (optional)
    bool has_reciprocity = false;
    float recip_amount = 0.0f, recip_time_s = 0.0f, recip_ref_s = 0.0f;
    std::array<float, 2> recip_log_e_range{};

    // D: Gradation and push
    float push = 0.0f, contrast = 1.0f;
    std::array<float, 3> fog{}, dmax{};
    std::array<std::array<float, 2>, 3> d_range{};
    std::vector<std::array<float, 10>> push_table;  // stops, shift R/G/B, contrast R/G/B, fog R/G/B
    std::array<float, 3> mod_shift{}, mod_gain{1, 1, 1}, mod_fog{};  // aging, process activity

    // B and output
    std::array<float, 3> amount_max{};
    std::array<float, 3> scan_gamma{}, filtration_cc{};
    float brightness_ev = 0.0f, black_density = 0.0f, curve_k = 0.0f, curve_e0 = 0.0f;
    float flare = 0.0f;
    std::array<float, 3> printer_points{}, print_amount_max{};
    std::array<std::array<float, 2>, 3> print_log_e_range{};
    // B&W paper (13 §6.1): times through filter 00/5, automatic, characteristic curves of both emulsions
    std::array<float, 2> paper_times{};
    float paper_auto_scale = 1.0f, paper_exposure_ev = 0.0f, paper_gamma_hard = 0.0f, paper_gamma_soft = 0.0f;
    float paper_dmax = 0.0f, paper_density_max = 0.0f;
    // Neutral output (film "Standard", docs/45): table "neutral_curves" (3, 1024) gives the relative exposure per
    // layer over the density 0 … amount_max; matrix to linear sRGB (row by row), mid-gray of the tone curve
    std::array<float, 9> neutral_to_rgb{};
    float neutral_mid_grey = 0.18f;
    float neutral_contrast = 1.0f;  // steepness of the neutral tone curve (toneContrast, docs/45)
    // Preserve the hue of highly saturated colors in the shoulder (scan and neutral, like lab hue.py); 0 = per-channel curve only
    float hue_keep = 1.0f;
    // Spread of the channel distances by the look matrix (max(saturation, 1)); only for the purity in keep_hue, 1 = without look
    float hue_spread = 1.0f;

    // Factory settings of the preset (film.json "defaults"): controls by name of the field table
    // (film/film_settings_fields.h) → value, e.g. disabled steps (docs/33 §4.2), lateral CA (§3.1),
    // bloom (docs/45). Controls not named keep the default of FilmSettings; everything changeable in the app.
    std::vector<std::pair<std::string, float>> setting_defaults;

    // Halation, adjacency effects and grain have been in modules since Plan 5b (halation, adjacency, grain; baked values per
    // bake.out in modules/<id>/module.yaml).

    // Creative blocks in the viewfinder (docs/13 §7). Graduated filter, light leak, multiple exposure, dodging and Sabattier are
    // in modules (graduated, light_leak, multi_exposure, dodge, sabattier_film, sabattier_paper) with the tables
    // "a_lut_grad", "leak" and "print_ev".
    // Light sources on the scene light: (1 − a) · L + a · Σ wₖ · G(rₖ) ⊛ L
    struct SceneOp {
        std::string op;  // glow, diffusion, veil
        float amount = 0.0f;
        std::vector<float> radii_um, weights;
    };
    std::vector<SceneOp> scene_ops;

    // Bake result of the modules, index kModule_<id> (film/module_bake.h, manifest block "modules")
    std::array<ModuleBaked, kModuleCount> modules;

    std::map<std::string, Table> tables;

    const Table* table(const std::string& name) const;
};

// Loads manifest.json and the .bin files from a folder. false + message on errors.
bool load_from_directory(const std::string& dir, PreviewTables& out, std::string& error);
// Like above, but from memory (e.g. app assets): manifest text and file name → content.
bool load_from_memory(const std::string& manifest_text, const std::map<std::string, std::string>& files,
                      PreviewTables& out, std::string& error);

// Push values (shift, contrast, fog per layer) for a push step, including creative uniforms.
void push_values(const PreviewTables& t, float push, std::array<float, 3>& shift, std::array<float, 3>& gain,
                 std::array<float, 3>& dfog);

float half_to_float(uint16_t h);

// Read a whole file as binary; false if it cannot be opened.
bool read_file(const std::string& path, std::string& out);

}  // namespace nlg::preview
