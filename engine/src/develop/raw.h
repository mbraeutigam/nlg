// Own raw stage v1 (docs/04 §3): read DNG, linearize, demosaicing (Malvar-He-Cutler), crop,
// blown-out highlights, DNG color matrices (color temperature as nearest point of the Planck curve, Krystek 1985), exposure meter.
// Mirror image of lab/nlglab/sources/raw.py; the rules are stated there.
#pragma once

#include <array>
#include <cstdint>
#include <map>
#include <string>
#include <vector>

#include "util/mat3.h"
#include "develop/opcodes.h"

namespace nlg::develop {

struct RawImage {
    int width = 0, height = 0;          // ActiveArea
    int active_x = 0, active_y = 0;     // corner of the ActiveArea in the stored raw image (tag 50829)
    std::vector<float> cfa;             // linear 0 … 1 (CFA raw image)
    std::vector<float> rgb;             // LinearRaw (already demosaiced): H × W × 3, linear 0 … 1; then cfa empty
    int pattern[2][2]{};                // color per position: 0 R, 1 G, 2 B
    int crop_y = 0, crop_x = 0, crop_h = 0, crop_w = 0;  // DefaultCrop relative to the ActiveArea
    std::map<int, std::vector<double>> tags;              // IFD 0 (color tags)
    int orientation = 1;
    std::vector<Opcode> opcodes2, opcodes3;               // lists 2 and 3 of the raw image IFD (list 1 when reading)
};

enum class Meter { Center, Spot, Average };

struct Scene {
    int width = 0, height = 0;
    std::vector<float> xyz;             // H × W × 3, gray card of the exposure meter = 0.18
    double cct = 0.0, meter_scale = 1.0, clipped_share = 0.0;
    double exposure = 0.0;              // exposure time in s × ISO of the raw frame, 0 = not in the file
    int orientation = 1;
};

// A raw value at or above this share of the white level counts as clipped (highlight reconstruction, burst merge)
inline constexpr float kClip = 0.995f;

// Largest DNG file that read_dng loads; larger files and files without a TIFF header are refused before allocating
inline constexpr long long kMaxDngFileBytes = 512ll << 20;

bool read_dng(const std::string& path, RawImage& out, std::string& error);
bool read_dng_memory(const uint8_t* data, size_t size, RawImage& out, std::string& error);

// Correlated color temperature in K for xy (nearest point of the Planck curve in uv, 1000 … 15000 K); planck_uv: curve after Krystek
void planck_uv(double t, double& u, double& v);
double xy_to_cct(double x, double y);
// Raw image → RGB (H × W × 3, not clipped, also negative like the mosaic), on several threads.
// generic_only: every pixel via the general path with edge mirroring (only for the comparison test; the result
// is bit-identical to the fast path in the image interior)
void demosaic_mhc(const RawImage& raw, std::vector<float>& rgb, bool generic_only = false);
// Remove hot single pixels in the mosaic (mirror image of lab sources/raw.py fix_hot_pixels, rule 2a), in place.
// s, o: NoiseProfile per color, neutral: AsShotNeutral. Returns: number of replaced pixels.
size_t fix_hot_pixels(RawImage& raw, const std::array<double, 3>& s, const std::array<double, 3>& o,
                      const std::array<double, 3>& neutral);
bool camera_to_xyz(const std::map<int, std::vector<double>>& tags, const std::array<double, 3>& neutral, Mat3& to_xyz,
                   double& cct, std::string& error);
// Metering region (face, docs/22): [x0, y0, x1, y1] in 0 … 1 of the image; empty = none. Like lab raw.meter_scale(region=…).
struct MeterRegion {
    double x0 = 0.0, y0 = 0.0, x1 = 0.0, y1 = 0.0;
    bool valid() const { return x1 > x0 && y1 > y0; }
};
constexpr double CENTER_BOOST_EV = 2.0;  // center-weighted: geometric mean at most this far above the average
constexpr double LOG_FLOOR_EV = 12.0;    // black counts in the logarithm like 12 stops below the highlights
constexpr double FACE_KEY = 1.25;       // face about ⅓ stop above middle gray
constexpr double FACE_LIMIT_EV = 2.0;   // at most this far from the center-weighted measurement

// Meter value of the viewfinder (docs/22 §4): center-weighted geometric mean (grid_meter) of the displayed camera image
// at release. The viewfinder is the central region 1/crop of the raw (zoom). value ≤ 0 = none.
// limit: The image becomes at most VIEW_LIMIT_EV brighter than after its own measurement (without face). Only without
// a tapped point and without a face: at night the noise floor of the viewfinder image is much higher than in the raw, the
// viewfinder's meter value would then make the raw stops too bright (docs/22 §4.1).
struct ViewMeter {
    double value = 0.0, crop = 1.0;
    bool limit = false;
    bool valid() const { return value > 0.0 && value < 1e30; }
};
constexpr int VIEW_GRID = 64;
constexpr double VIEW_LIMIT_EV = 1.0;  // ViewMeter::limit: at most this much brighter than the own measurement  // width of the brightness grid; height by the aspect ratio

// Brightness grid (box mean) of the region 1/crop around the center: VIEW_GRID × round(VIEW_GRID · h / w).
// y points to Y, step stride values per pixel (3 for XYZ). Like lab raw.luma_grid.
std::vector<float> luma_grid(const float* y, int stride, int width, int height, double crop, int& grid_w, int& grid_h);
// Center-weighted geometric mean of a grid: highlights limited to the 99.5% quantile p, floor
// p · 2^−LOG_FLOOR_EV, Gauss σ = 0.35 of the edges. Viewfinder and development meter the same way (lab raw.grid_meter).
double grid_meter(const std::vector<float>& grid, int grid_w, int grid_h);

// Low light (docs/22 §7, like lab raw.low_light): with very little signal, black level errors of the sensor
// determine the color. Level as log2 of the signal relative to white (camera RGB after the opcodes).
constexpr double LOW_WB_CCT = 5500.0;   // default white balance when the camera's estimate does not hold
constexpr double LOW_WB_LO = -13.0;     // measured green below it: only the default
constexpr double LOW_WB_HI = -11.5;     // above it: only the camera's white balance
constexpr double LOW_FADE_LO = -13.0;   // local signal below it: gray
constexpr double LOW_FADE_HI = -10.5;   // above it: full color
constexpr int LOW_FADE_DIV = 512;       // radius of the box mean: long side / LOW_FADE_DIV (at least 1)
constexpr double GAIN_LIMIT_EV = 9.5;   // highest gain of the measurement (scale on camera RGB, white = 1)

// Camera neutral (green = 1) for the Planck color temperature t, color matrix weighted by t like camera_to_xyz.
bool neutral_for_cct(const std::map<int, std::vector<double>>& tags, double t, std::array<double, 3>& neutral,
                     std::string& error);
// Camera RGB of the region (w × h, row stride stride pixels, 3 values per pixel) in low light, in place:
// white balance to the default, color to gray. neutral is replaced; level = measured green (log2).
bool low_light(float* rgb, int stride, int w, int h, std::array<double, 3>& neutral,
               const std::map<int, std::vector<double>>& tags, double crop, double& level, std::string& error);

// Hue of very pure, bright colors from the neighborhood (like lab raw.hue_smooth): against colored speckles on traffic lights,
// tail lights and green signs whose weak channels jump in the noise.
constexpr double HUE_PURITY_LO = 0.85;  // purity 1 − min/max (white-balanced sRGB) below it: unchanged
constexpr double HUE_PURITY_HI = 0.95;  // above it: hue entirely from the neighborhood
constexpr int HUE_DIV = 1000;           // radius of the box: long side / HUE_DIV (at least 1)
constexpr double HUE_Q_MIN = -1.0;       // lower bound of the ratio to the brightest channel (near-black pixels)
// Camera RGB of the region (w × h, row stride stride pixels) in place; neutral: white balance for the conversion to sRGB.
bool hue_smooth(float* rgb, int stride, int w, int h, const std::array<double, 3>& neutral,
                const std::map<int, std::vector<double>>& tags, std::string& error);

// With a valid view: scale that brings the raw to the meter value of the viewfinder (meter and face then do not count).
double meter_scale(const std::vector<float>& xyz, int width, int height, Meter meter, const MeterRegion& region = {},
                   const ViewMeter& view = {});
// max_size > 0: box mean to at most this long side (preview image of the development space).
// Frees raw.cfa after demosaicing (memory, 12 M3); XYZ is created in the demosaicing buffer.
bool develop_scene(RawImage& raw, Meter meter, Scene& out, std::string& error, int max_size = 0,
                   const MeterRegion& region = {}, const ViewMeter& view = {});

// develop_scene in two parts (docs/49 RAW-12): raw_stage runs hot pixels, demosaic, highlights, denoise and opcodes on
// the whole ActiveArea at full resolution; finish_scene runs the rest (preview shrink, low light, hue, matrix, meter).
// The darkroom keeps the RawStage (12 B/pixel), so the region at full resolution needs no second development.
struct RawStage {
    std::vector<float> rgb;  // camera RGB, width × height × 3
    int width = 0, height = 0, crop_x = 0, crop_y = 0, crop_w = 0, crop_h = 0, orientation = 1;
    std::array<double, 3> neutral{1.0, 1.0, 1.0};
    bool linear_raw = false;
    size_t clipped = 0;  // clipped pixels in the crop, at full resolution
    std::map<int, std::vector<double>> tags;  // taken over from the RawImage
};
// Frees raw.cfa and takes over raw.tags.
bool raw_stage(RawImage& raw, RawStage& st, std::string& error);
// keep = true: st.rgb stays unchanged (copied when not shrunk); otherwise it is used up.
bool finish_scene(RawStage& st, bool keep, Meter meter, Scene& out, std::string& error, int max_size = 0,
                  const MeterRegion& region = {}, const ViewMeter& view = {});

// Times of the last raw stage of this thread in ms (measurement on the device, docs/12 M3).
struct RawTimings {
    double read = 0, demosaic = 0, highlights = 0, denoise = 0, opcodes = 0, xyz = 0;
    // Breakdown of xyz: preview image, low light, hue of pure colors, matrix to XYZ (with shifting),
    // metering, scaling
    double xyz_shrink = 0, xyz_low_light = 0, xyz_hue = 0, xyz_matrix = 0, xyz_meter = 0, xyz_scale = 0;
};
RawTimings& last_raw_timings();

}  // namespace nlg::develop
