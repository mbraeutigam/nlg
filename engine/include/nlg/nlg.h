// Public C interface of the NLG engine (docs/12 §4).
// Kept stable for JNI (app) and later the desktop. All strings are UTF-8.
#pragma once

#ifdef __cplusplus
extern "C" {
#endif

typedef struct nlg_engine nlg_engine;

typedef enum nlg_result {
    NLG_OK = 0,
    NLG_ERROR_VULKAN = 1,      // Vulkan unavailable or device cannot be created
    NLG_ERROR_INVALID = 2,     // invalid argument
    NLG_ERROR_SELFTEST = 3,    // self-test returned wrong values
    // Vulkan device lost (or a GPU job did not finish in time). Permanent: every later call on this developer and its
    // darkroom sessions fails the same way; destroy them and create a new developer. The message starts with
    // "device lost: ".
    NLG_ERROR_DEVICE_LOST = 4
} nlg_result;

typedef struct nlg_engine_info {
    char engine_version[32];
    char device_name[256];
    char vulkan_version[32];
} nlg_engine_info;

// Create the engine with a Vulkan device (compute queue). On error the reason is in `message`.
nlg_result nlg_engine_create(nlg_engine** out, char* message, int message_size);
void nlg_engine_destroy(nlg_engine* engine);

nlg_result nlg_engine_get_info(const nlg_engine* engine, nlg_engine_info* info);

// Self-test: small compute shader on the GPU, result is checked on the CPU.
nlg_result nlg_engine_selftest(nlg_engine* engine, char* message, int message_size);

// Folder for compiled shaders (Vulkan pipeline cache), e.g. the app's cache folder; set before the first viewfinder or
// the first development. NULL/empty: memory only.
void nlg_set_cache_dir(const char* dir);

// --- Crash reports (M6, local, on request only) -------------------------------------------------------
// dir = folder for reports: enable the signal handler for native crashes; NULL/empty: disable (previous handlers
// restored). Nothing is sent.
void nlg_crash_reports(const char* dir);
// Test: write a report without a crash (1 = written, 0 = off).
int nlg_crash_reports_test_write(void);

// --- Viewfinder (M1: pass the camera image through without a copy; from M2 with film chain) ---------------------------
#include <stdint.h>

struct ANativeWindow;
struct AHardwareBuffer;
typedef struct nlg_viewfinder nlg_viewfinder;

typedef struct nlg_viewfinder_stats {
    uint64_t frames;          // displayed frames
    uint64_t dropped;         // dropped frames
    double last_ms;           // last frame() call incl. waiting for the GPU
    double mean_ms;           // moving average
    double fps;               // from the camera timestamps
    int buffer_width, buffer_height;
    int surface_width, surface_height;
    uint64_t external_format; // 0 = known VkFormat
    uint32_t vk_format;
    int film_active;          // film preview is running (M2)
    uint64_t crossfade_frames; // frames with a crossfade when changing film
    uint64_t film_changes;     // films applied (docs/17 §4.5)
    uint64_t prebake_hits;     // set_film_pack with prebaked tables
    uint64_t prebake_misses;   // set_film_pack with a fresh bake
    uint64_t slow_frames;      // frames over 30 ms (docs/38)
    uint64_t late_frames;      // gap to the previous image over 1.5 camera intervals (docs/38 §13)
    int develop_active;        // running photo developments (docs/38 §13)
    uint64_t develop_started;  // photo developments started since launch
    char last_error[256];
    double p50_ms, p95_ms;    // median and 95th percentile of last_ms over the last 256 frames (docs/32 §3)
    double gpu_meter_ms, gpu_pre_ms, gpu_film_ms;  // GPU time per pass (moving average), 0 without timestamps
} nlg_viewfinder_stats;

// Uniform values of the film preview: change without rebaking (docs/08 §3).
typedef struct nlg_film_settings {
#include "nlg/gen/film_settings_fields.inc"
} nlg_film_settings;

// Number of controls in nlg_film_settings (NLG_FILM_SETTING_COUNT) and the qualified name (<module>.<control>) of the
// control at position index in field order; NULL outside 0 … count − 1. The app uses it to check its table.
int nlg_film_setting_count(void);
const char* nlg_film_setting_name(int index);

// Own Vulkan context with display extensions (swapchain, AHardwareBuffer import, YCbCr sampler).
nlg_result nlg_viewfinder_create(nlg_viewfinder** out, char* message, int message_size);
void nlg_viewfinder_destroy(nlg_viewfinder* viewfinder);
nlg_result nlg_viewfinder_attach(nlg_viewfinder* viewfinder, struct ANativeWindow* window, char* message, int message_size);
void nlg_viewfinder_detach(nlg_viewfinder* viewfinder);
// rotation_degrees: clockwise rotation that turns the camera image upright; mirror ≠ 0 for the front camera.
void nlg_viewfinder_set_orientation(nlg_viewfinder* viewfinder, int rotation_degrees, int mirror);
// Shows a camera frame. Returns only when the GPU has read the buffer.
nlg_result nlg_viewfinder_frame(nlg_viewfinder* viewfinder, struct AHardwareBuffer* buffer, int64_t timestamp_ns,
                                    char* message, int message_size);
nlg_result nlg_viewfinder_get_stats(const nlg_viewfinder* viewfinder, nlg_viewfinder_stats* stats);
// Diagnostics (docs/38 §13): camera counters since launch (images dropped by the ImageReader, changes of the repeating request)
void nlg_viewfinder_note_camera(nlg_viewfinder* viewfinder, uint64_t dropped, uint64_t requests);
// Turns the film preview off. Films come only from signed packs (nlg_viewfinder_set_film_pack).
void nlg_viewfinder_clear_film(nlg_viewfinder* viewfinder);
// Look of an image (docs/12 §5): everything that determines the baking of the film tables. Shared by viewfinder
// (nlg_viewfinder_set_film_pack …), development (nlg_develop_request.look) and darkroom (nlg_darkroom_set_look).
// film, output: short names from the pack (e.g. "warm400", "neutral"); cct_k: scene light in K (development and
// darkroom: 0 = from the capture); exposure_index 0 = nominal sensitivity.
// filters: front filters from creative.json, comma-separated in the order in front of the lens (NULL/empty = none);
// aging: aging (NULL/empty = fresh film); cross ≠ 0: cross processing (output from the crossed outputs).
// adjust: adjustments as JSON (NULL/empty = none), {"groups": {"grain": "bwneutral400"}, "values":
// {"halation.radiusUm": 200}}: groups from other films and baked values per schema.json (docs/12 M5; format 2:
// keys <plugin>.<path>, the parameters of the module plugins are in modules/<id>/module.yaml);
// creative blocks (docs/13 §7): "modules": ["verlauf2-weich", …] from creative.json, "moduleValues":
// {"graduated.angleDeg": 30}, "fNumber": aperture. In development additionally "exposures": further DNGs of the
// multiple exposure.
typedef struct nlg_look {
    const char* pack_dir;
    const char* film;
    const char* output;
    const char* filters;
    const char* aging;
    int cross;
    double cct_k;
    double exposure_index;
    const char* adjust;
} nlg_look;

// Bake the film preview from a preset pack on the device (docs/12 §5).
nlg_result nlg_viewfinder_set_film_pack(nlg_viewfinder* viewfinder, const nlg_look* look, char* message,
                                            int message_size);
// Prebaking for the preset carousel (docs/17 §4.3): same arguments as set_film_pack, the tables only go into the
// cache (at most 6, most recently used are kept); set_film_pack takes them from there. May run on a different
// thread than set_film_pack. The light counts in steps of 10 mired.
nlg_result nlg_viewfinder_prebake_film_pack(nlg_viewfinder* viewfinder, const nlg_look* look, char* message,
                                                int message_size);
// 1 if set_film_pack with this look would manage without baking.
int nlg_viewfinder_film_pack_ready(const nlg_viewfinder* viewfinder, const nlg_look* look);
void nlg_viewfinder_clear_prebaked(nlg_viewfinder* viewfinder);
void nlg_viewfinder_set_film_settings(nlg_viewfinder* viewfinder, const nlg_film_settings* settings);
// HQ preview in the viewfinder (docs/09 §4.1): 0 = without lateral CA, color fringing, halation, adjacency effects, bloom and light sources; film tables
// and grain remain. Viewfinder only, the photo never changes. Default 1.
void nlg_viewfinder_set_hq_preview(nlg_viewfinder* viewfinder, int on);
// Format of the photo (long : short side, 0 = whole camera image) as the reference of the vignette in the viewfinder. Default 0.
void nlg_viewfinder_set_frame_aspect(nlg_viewfinder* viewfinder, double aspect);
// Multiple exposure (docs/13 §4.1): capture the exposure of the next frame as a ghost image (summed), discard,
// number of captured ones. Takes effect if the pack baking contains the block "multi-exposure".
void nlg_viewfinder_capture_exposure(nlg_viewfinder* viewfinder);
// Ghost image from an image (RGBA 8 bit, row stride in pixels, position of the camera image) instead of the next frame.
nlg_result nlg_viewfinder_set_ghost_rgba(nlg_viewfinder* viewfinder, const uint8_t* rgba, int width, int height);
void nlg_viewfinder_clear_exposures(nlg_viewfinder* viewfinder);
int nlg_viewfinder_exposure_count(const nlg_viewfinder* viewfinder);
// Exposure meter (docs/22 §4): center-weighted geometric mean of the last displayed camera image (linear Y,
// before all corrections); 0 = none yet. For nlg_develop_request.view_meter.
double nlg_viewfinder_meter(const nlg_viewfinder* viewfinder);
// Need for global lift of the viewfinder in EV, relative to the camera without exposure compensation (docs/22 §6);
// positive = scene too dark. 0 = no measurement yet.
double nlg_viewfinder_lift_need(const nlg_viewfinder* viewfinder);
// Exposure of the camera per frame (s × ISO/100 × boost/100) at the sensor timestamp and the exposure compensation of the
// auto mode in this frame (comp_ev in EV, negative = tighter, HDR underexposure); the viewfinder computes it back out.
void nlg_viewfinder_set_frame_exposure(nlg_viewfinder* viewfinder, int64_t timestamp_ns, double exposure, double comp_ev);
// Camera calibration (docs/22 §6.1): raw grid (w × h cells, camera RGB linear) for the frame with timestamp_ns; color matrices
// (cm2, cc1, cc2 may be nullptr) and the neutral point of the camera turn it into linear sRGB. Runs on a
// background thread. calib_reset discards the measurement (camera start).
void nlg_viewfinder_calib_raw(nlg_viewfinder* viewfinder, int64_t timestamp_ns, const float* camera_rgb, int w, int h,
                              const double cm1[9], const double cm2[9], const double cc1[9], const double cc2[9],
                              int illuminant1, int illuminant2, const double neutral[3]);
void nlg_viewfinder_calib_reset(nlg_viewfinder* viewfinder);
// Frames per second for take_detect_frame (depth estimation of the bokeh and of the modules that read the depth of
// the scene), 0 = none.
void nlg_viewfinder_set_detect_rate(nlg_viewfinder* viewfinder, double hz);
// Newest image for detection in rgb (3 bytes per pixel, at most capacity bytes): 1 with width, height; 0 = none
// new (or capacity too small).
int nlg_viewfinder_take_detect_frame(nlg_viewfinder* viewfinder, uint8_t* rgb, int capacity, int* width, int* height);
// Bokeh in the viewfinder (docs/35 K6). on = 0 turns it off. lens: aperture, focal length (mm), distance of depth 1 (m), blades,
// roundness, bright edge, soft share, spherical aberration, longitudinal chromatic aberration (µm), then the
// lens values from docs/42: blade curvature, squeeze, apodization, strength and count of onion rings, mask
// (0 none, 1 ring, 2 sieve, 3 two-hole, 4 slit, 5 crescent, 6 color-split, 7 grid), first and second number of the mask,
// rotation of the mask (°), half lens: diopters, direction (°), position, transition width; last the EXIF orientation of the
// screen relative to the upright photo (1, 3, 6, 8); then the lens values from docs/43: rotation of the
// blades (°), sawtooth, width of the bright edge (exponent), bright core, one-sided brightness and its direction (°),
// spherochromatism, half width of the band of the stripe diopter, third number of the
// mask. Masks from 8: struts, three-color holes, color zones, spiral, checkerboard, rings, spokes, sunflower,
// stripes, carpet. Exactly NLG_VIEWFINDER_BOKEH_VALUES values in this
// order. depth: w × h values, position of the camera buffer, 1 = near; focus_u, focus_v: focus point in the
// camera buffer (0 … 1). Without depth (depth = NULL) the image stays sharp. The depth is reloaded only on a new call,
// so the call may come per estimate (the engine copies it without waiting for the GPU).
#define NLG_VIEWFINDER_BOKEH_VALUES 32
// Depth of the scene for the modules that read it (module.yaml reads: [scene.depth], e.g. haze): w × h values in the
// orientation of the camera buffer over the whole buffer, rows from the top, 1 = near; depth = NULL removes it. The
// engine copies the values and gives them to the film before the next image.
void nlg_viewfinder_set_scene_depth(nlg_viewfinder* viewfinder, const float* depth, int w, int h);
void nlg_viewfinder_set_bokeh(nlg_viewfinder* viewfinder, int on, const float* lens, const float* depth, int w, int h,
                              float focus_u, float focus_v);
// Named input of a module (modules/<id>/module.yaml inputs), n values = size of the input. E.g. double exposure
// (docs/26): multi_exposure.ev_last/ev_others (NaN = evEach of the block), position of the ghost image multi_exposure.matrix
// (4 values row by row around the image center) and .shift (offset in fractions of the long side). Persists across film changes.
// Unknown module, unknown input, wrong count or an input with set_by: engine: NLG_ERROR_INVALID.
nlg_result nlg_viewfinder_set_module_inputs(nlg_viewfinder* viewfinder, const char* module, const char* input,
                                            const float* v, int n);
// Current values (after set_film: default values of the preset).
nlg_result nlg_viewfinder_get_film_settings(const nlg_viewfinder* viewfinder, nlg_film_settings* settings);

// --- Development (M3): DNG → film at full resolution → sRGB 8 bit ----------------------------------
#include <stddef.h>

typedef struct nlg_developer nlg_developer;

typedef struct nlg_develop_request {
    const char* dng_path;
    nlg_look look;                        // cct_k 0 = from the capture (neutral color)
    int meter;                            // 0 center-weighted, 1 spot, 2 average
    const nlg_film_settings* settings;  // NULL = default values of the film
    // Output (docs/09 §3): 0 = RGBA 8 bit as before, 1 = JPEG, 2 = TIFF 16 bit, 3 = JPEG XL, 4 = RGBA 8 bit as a
    // file result (upright, cropped; the app encodes WebP); result upright
    int output_format;
    int color_space;                      // 0 = sRGB, 1 = Display P3
    double aspect;                        // long : short side, 0 = whole image
    double format_long_mm;                // long side of the film format (grain scale), 0 = 36
    double megapixels;                    // 0 = full size
    int quality;                          // JPEG 1 … 100
    int subsampling420;                   // JPEG: ≠ 0 = 4:2:0, otherwise 4:4:4
    const uint8_t* exif;                  // APP1 content ("Exif\0\0" …), NULL = none
    size_t exif_size;
    double zoom;                          // crop after the format (docs/14 §4.4): ratio ≥ 1, 0/1 = none
    int frame_long, frame_short;          // reference frame of the photo size (e.g. 4080 × 3072), 0 = by megapixels (docs/21)
    double meter_region[4];               // face [x0, y0, x1, y1] in 0 … 1 of the raw (docs/22); all 0 = none
    double view_meter;                    // viewfinder measurement (docs/22 §4), 0 = none (then own measurement)
    int view_limit;                       // 1 = photo at most 1 stop brighter than the own measurement (docs/22 §4.1)
} nlg_develop_request;

typedef struct nlg_develop_info {
    int width, height, orientation;       // orientation as EXIF/TIFF (1 = upright)
    size_t encoded_size;                  // size of the encoded file (output_format 1 … 4), otherwise 0
    double cct_k, clipped_share;
    double raw_ms, bake_ms, render_ms;
    char status[32];
} nlg_develop_info;

// Own Vulkan context without display; may run on its own thread (do not use concurrently).
nlg_result nlg_developer_create(nlg_developer** out, char* message, int message_size);
void nlg_developer_destroy(nlg_developer* developer);
// Have the shaders for development compiled in advance (small gray field through the film pass).
nlg_result nlg_developer_warm_up(nlg_developer* developer, const char* pack_dir, const char* film, const char* output,
                                 char* message, int message_size);
// Develops; the result (width × height × 4 bytes RGBA) stays in the developer until copied.
nlg_result nlg_develop(nlg_developer* developer, const nlg_develop_request* request, nlg_develop_info* info,
                           char* message, int message_size);
nlg_result nlg_developer_copy_rgba(nlg_developer* developer, uint8_t* dst, size_t capacity);
// Encoded file of the last development: pointer and size, valid until the next development or until
// nlg_developer_release_encoded (frees it). Error if none is available.
nlg_result nlg_developer_encoded(const nlg_developer* developer, const uint8_t** data, size_t* size);
void nlg_developer_release_encoded(nlg_developer* developer);
// ICC profile of the output space (0 sRGB, 1 Display P3), e.g. for WebP; returns the size, copies up to capacity.
size_t nlg_icc_profile(int color_space, uint8_t* dst, size_t capacity);

// --- Kernel image of a lens for selection in the app (docs/42 §6.5) ------------------------------
// lens_json: values of the lens as a JSON object (names as in the "bokeh" entry of the adjustments). signed_radius:
// circle of confusion in pixels (< 0 behind, > 0 in front of the focal plane). Writes the kernel per color channel to rgb
// (size × size × 3 values, rows from the top, normalized to the largest value 1) and returns the edge length size;
// 0 on an error or if capacity (number of floats) is not enough.
int nlg_bokeh_kernel(const char* lens_json, float signed_radius, float* rgb, int capacity);

// --- Scene light from the camera's white balance (docs/12 §9) ----------------------------------------
// Color temperature of the neutral color (CaptureResult.SENSOR_NEUTRAL_COLOR_POINT) with the camera's DNG color matrices,
// like the raw stage (Robertson, interpolation over 1/CCT). Matrices row by row; NULL = missing (cm1 is required).
// illuminant: EXIF LightSource code of the matrix (e.g. 17 = standard illuminant A, 21 = D65).
nlg_result nlg_scene_cct(const double cm1[9], const double cm2[9], const double cc1[9], const double cc2[9],
                             int illuminant1, int illuminant2, const double neutral[3], double* cct);

// --- Burst merge (docs/04 §3, stage A) ------------------------------------------------------------------
// Merges n DNGs of the same series (same exposure) onto frame ref and writes a 16-bit DNG to out_path
// (color tags and opcodes of the reference, NoiseProfile divided by the effective frame count). No GPU needed.
typedef struct nlg_merge_info {
    int width, height, frames;
    double n_eff, mean_weight;
} nlg_merge_info;

nlg_result nlg_merge_dngs(const char* const* paths, int n, int ref, const char* out_path, nlg_merge_info* info,
                              char* message, int message_size);

// --- Burst modes (docs/50 C1): align the frames globally onto frame ref, in place ----------------------------------
// shifts (optional, 2 · n ints): shift per frame in raw pixels (dy, dx). No GPU needed.
nlg_result nlg_align_burst_dngs(const char* const* paths, int n, int ref, int* shifts, char* message, int message_size);

// --- HDR merge of an exposure bracket (docs/16 M2/M3) ----------------------------------------------------------
// exposures: exposure per frame (time × gain); blend_ref ≠ 0: M3 (frame ref is the merged series, the
// others count only near their white level). Writes a 16-bit DNG with BaselineExposure.
typedef struct nlg_bracket_info {
    int width, height, frames;
    double n_eff, scale, baseline_ev, min_ghost;
} nlg_bracket_info;

nlg_result nlg_merge_bracket_dngs(const char* const* paths, const double* exposures, int n, int ref, int blend_ref,
                                      const char* out_path, nlg_bracket_info* info, char* message, int message_size);

// --- Long exposure (docs/25) -------------------------------------------------------------------------------
// begin: first frame as DNG (metadata); add: further frames directly from the camera buffer (16 bit, row stride in
// pixels, black level per Bayer position 2 × 2, white level); finish: writes the DNG and frees the stack.
typedef struct nlg_stack nlg_stack;
typedef struct nlg_stack_info {
    int width, height, frames;
    double mean_shift;
} nlg_stack_info;

nlg_result nlg_stack_begin(const char* ref_dng, int trails, int align, nlg_stack** out, char* message,
                               int message_size);
nlg_result nlg_stack_add(nlg_stack* stack, const uint16_t* raw, int width, int height, int row_stride,
                             const float black[4], float white, char* message, int message_size);
nlg_result nlg_stack_finish(nlg_stack* stack, const char* out_path, nlg_stack_info* info, char* message,
                                int message_size);
void nlg_stack_destroy(nlg_stack* stack);

// --- Darkroom (M5): preview image, change look (bakes), controls (render only) ----------------
typedef struct nlg_darkroom nlg_darkroom;

typedef struct nlg_darkroom_info {
    int width, height, orientation;   // preview image before rotation, cropped to the format (aspect, zoom)
    int scene_width, scene_height;    // whole preview image without crop, before rotation
    double measured_cct_k;            // from the capture
    double look_cct_k;                // used for the current look
    char status[32];                  // "original" or "estimate" (estimate: aging, cross)
} nlg_darkroom_info;

// Opens a DNG with the developer (shares context and pack). max_size: long side of the preview image.
// view_meter, view_limit, zoom: viewfinder measurement, its limit and zoom as in nlg_develop_request (0 = none).
// aspect: format as nlg_output_options.aspect (0 = whole image); preview image and region show, like the photo, only
// the crop from aspect and zoom. format_long_mm: film format as nlg_output_options.format_long_mm (0 = 36 mm); grain
// and halation of the preview at the scale of the photo.
nlg_result nlg_darkroom_open(nlg_developer* developer, const char* dng_path, int max_size, int meter,
                                 double view_meter, int view_limit, double zoom, double aspect, double format_long_mm,
                                 nlg_darkroom** out, char* message, int message_size);
void nlg_darkroom_close(nlg_darkroom* darkroom);
// Other format (aspect, format_long_mm as in nlg_darkroom_open) for the same capture. 1 = it differs: call
// nlg_darkroom_set_look before the next render and open the region again; 0 = unchanged.
int nlg_darkroom_set_format(nlg_darkroom* darkroom, double aspect, double format_long_mm);
// Change look (bakes); cct_k 0 = from the capture.
nlg_result nlg_darkroom_set_look(nlg_darkroom* darkroom, const nlg_look* look, char* message, int message_size);
nlg_result nlg_darkroom_get_info(const nlg_darkroom* darkroom, nlg_darkroom_info* info);
nlg_result nlg_darkroom_get_defaults(const nlg_darkroom* darkroom, nlg_film_settings* settings);
// settings = NULL: default values of the look. dst: width × height × 4 bytes RGBA (sRGB).
nlg_result nlg_darkroom_render(nlg_darkroom* darkroom, const nlg_film_settings* settings, uint8_t* dst,
                                   size_t capacity, char* message, int message_size);
// Multiple exposure (docs/26 §6): develop earlier partial exposures (DNG) once; they apply to every look.
nlg_result nlg_darkroom_add_exposures(nlg_darkroom* darkroom, const char* const* paths, int n, char* message,
                                          int message_size);
// Named input of a module like nlg_viewfinder_set_module_inputs, e.g. weighting and position of the earlier
// exposure (multi_exposure.ev_last, .ev_others, .matrix, .shift). Also applies to every later look. Unknown
// module, unknown input, wrong count or an input with set_by: engine: NLG_ERROR_INVALID.
nlg_result nlg_darkroom_set_module_inputs(nlg_darkroom* darkroom, const char* module, const char* input, const float* v,
                                          int n);
// Zoom: prepare a region region_w × region_h at full resolution (develops the raw once completely). size: width
// and height of the whole image at full resolution, then width and height of the region (each before rotation).
nlg_result nlg_darkroom_open_detail(nlg_darkroom* darkroom, int region_w, int region_h, int size[4], char* message,
                                    int message_size);
// Draw the region with its corner as close to x, y as possible (RGBA 8 bit, sRGB); origin: actual corner (clamped at the edge).
nlg_result nlg_darkroom_render_detail(nlg_darkroom* darkroom, const nlg_film_settings* settings, int x, int y,
                                      uint8_t* dst, size_t capacity, int origin[2], char* message, int message_size);

#ifdef __cplusplus
}
#endif
