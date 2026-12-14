// Viewfinder (M1): camera frames as AHardwareBuffer without a copy into Vulkan, display via the swapchain of a SurfaceView.
// From M2 the film chain runs here as a merged pass (docs/08 §4).
#pragma once

#include <android/hardware_buffer.h>
#include <android/native_window.h>

#include <array>
#include <atomic>
#include <chrono>
#include <cstdint>
#include <deque>
#include <limits>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

#include "develop/plate_light.h"
#include "film/film_pass.h"
#include "film/film_extras.h"
#include "multi_exposure/prepass/multi_exposure.h"  // Viewfinder holds MultiExposure (Plan 5b, scope cut 4)
#include "viewfinder/camera_calib.h"
#include "viewfinder/frame_diag.h"
#include "viewfinder/meter.h"
#include "viewfinder/metering.h"
#include "viewfinder/transform.h"
#include "vk/context.h"

namespace nlg::viewfinder {

struct Stats {
    uint64_t frames = 0;          // displayed frames
    uint64_t dropped = 0;         // discarded frames (no surface, swapchain outdated, error)
    double last_ms = 0.0;         // duration of the last frame() call (CPU, including waiting for the GPU)
    double mean_ms = 0.0;         // moving average
    double fps = 0.0;             // from the camera timestamps
    int buffer_width = 0, buffer_height = 0;
    int surface_width = 0, surface_height = 0;
    uint64_t external_format = 0;  // 0 = known VkFormat
    uint32_t vk_format = 0;
    bool ycbcr_conversion = false;  // YCbCr sampler active
    bool film_active = false;       // film preview running (M2)
    uint64_t crossfade_frames = 0;  // frames with crossfade from the previous film (07 §6)
    uint64_t startup_hidden = 0;    // frames black at startup instead of the raw image (film/exposure not ready yet)
    uint64_t film_skipped = 0;      // frames skipped while the pipeline of a new film is being compiled
    uint64_t film_changes = 0;      // films applied (docs/17 §4.5)
    uint64_t slow_frames = 0;       // frames over 30 ms (docs/38)
    uint64_t late_frames = 0;       // gap to the previous displayed image over 1.5 camera intervals (docs/38 §13)
    double p50_ms = 0.0, p95_ms = 0.0;  // median and 95th percentile of last_ms over the last 256 frames (docs/32 §3)
    // GPU time per pass (moving average like mean_ms): metering grid, prepasses, film pass; 0 without timestamps
    double gpu_meter_ms = 0.0, gpu_pre_ms = 0.0, gpu_film_ms = 0.0;
    std::string last_error;
};

// Error of frame() after VK_ERROR_DEVICE_LOST: the viewfinder stays unusable, the owner must create a new one (VF-02).
// Same text as Viewfinder.DEVICE_LOST in core/engine.
inline constexpr const char kDeviceLost[] = "Vulkan device lost";

class Viewfinder {
public:
    explicit Viewfinder(const vk::Context& ctx);
    ~Viewfinder();
    Viewfinder(const Viewfinder&) = delete;
    Viewfinder& operator=(const Viewfinder&) = delete;

    bool attach(ANativeWindow* window, std::string& error);
    void detach();
    // rotation: clockwise rotation that makes the camera image upright; mirror: front camera
    void set_orientation(int rotation_degrees, bool mirror);
    // Draws a frame and waits until the GPU has read it (the buffer may then go back to the camera).
    // Returns kDeviceLost at once, without Vulkan calls, once the device is lost.
    bool frame(AHardwareBuffer* buffer, int64_t timestamp_ns, std::string& error);
    Stats stats() const;

    // Film preview (M2): load tables or switch off with nullptr (pass-through as in M1).
    bool set_film(const preview::PreviewTables* tables, std::string& error);
    void set_film_settings(const preview::FilmSettings& settings);
    preview::FilmSettings film_settings() const;
    // Multiple exposure (docs/13 §4.1): capture or discard the exposure of the next frame as a ghost image.
    void capture_exposure();
    // Ghost image from an image (RGBA, in the orientation of the camera image) instead of from the next frame (docs/26 §4)
    void set_ghost(AHardwareBuffer* buffer);
    void clear_exposures();
    int exposure_count() const;
    // Meter value of the exposure meter (docs/22 §4) for the most recently displayed frame: brightness that the film saw
    // (without the HDR underexposure and without the controls); 0 = none yet or the meter failed. Without a lock, like
    // lift_need, exposure_count, film_settings and set_hq_preview (the main thread polls them; docs/38 §13).
    double meter() const;
    // Lift needed in EV without correction of the camera (DisplayLift::need), for brightening via the camera.
    double lift_need() const;
    // Camera exposure per frame (time in s × ISO/100 × boost/100) for the sensor timestamp and the
    // exposure compensation of the auto mode in this frame (comp_ev, EV, negative = tighter; HDR underexposure). The
    // viewfinder shows the image of the camera auto mode and only back-calculates this compensation (docs/22 §6).
    void set_frame_exposure(int64_t timestamp_ns, double exposure, double comp_ev);
    // Camera calibration against the raw (docs/22 §6.1): raw grid for the frame timestamp_ns (background thread)
    void calib_raw(int64_t timestamp_ns, const float* camera_rgb, int w, int h, const double cm1[9], const double cm2[9],
                   const double cc1[9], const double cc2[9], int illuminant1, int illuminant2, const double neutral[3]);
    void calib_reset();  // camera start: discard measurement, release imported buffers and retry a failed meter
    // Set input input of the module module (FilmPass::set_module_inputs by name), e.g. the weighting
    // (multi_exposure.ev_last/ev_others, NaN = evEach of the block) and the position of the ghost image (matrix, shift;
    // docs/26). Remembered and set again after a film change; the size of the viewfinder image (multi_exposure.image_px)
    // is set by the viewfinder itself. Unknown module, unknown input, wrong number n or an input with
    // set_by: engine (multi_exposure.count/image_px, adjacency.amount): false.
    bool set_module_inputs(const char* module, const char* input, const float* v, int n);
    // Inputs of the module module (index kModule_<id>) in the current film; empty without a film (tests, diagnostics)
    preview::ModuleInputs film_module_inputs(int module) const;
    // Images for the depth estimation of the bokeh: > 0 switches them on, 0 = none. An image is drawn only after
    // take_detect_frame found none, so it is at most a few frames old when the model starts (VF-04).
    void set_detect_rate(double detect_hz);
    // Newest image for detection: RGB, 3 bytes per pixel, in the orientation of the camera buffer; false = none new
    bool take_detect_frame(std::vector<uint8_t>& rgb, int& w, int& h);
    // Bokeh in the viewfinder (docs/35 K6): depth, focus point and lens; on = false switches it off. As long as it is on,
    // the viewfinder also draws the images for take_detect_frame (depth estimation in the app).
#if NLG_BOKEH
    void set_bokeh(preview::ViewBokehParams params);
#endif
    // Depth of the scene for the modules with reads: [scene.depth] (e.g. haze): relative inverse depth, 1 = near, rows
    // from the top, in the orientation of the camera buffer over the whole buffer (like the bokeh depth); empty = none.
    // frame() gives it to the film before the next image (and again after a film change).
    void set_scene_depth(std::vector<float> depth, int width, int height);
    // HQ preview in the viewfinder (docs/09 §4.1, docs/07 §9); false: without lateral CA, color fringing, halation, adjacency
    // effects, bloom and light sources (preview::without_hq, FilmExtras::set_hq). Film tables and grain stay, the photo never changes.
    // Takes effect from the next image.
    void set_hq_preview(bool on);
    // Format of the photo (long : short side, 0 = whole camera image). The viewfinder shows the whole camera image with a mask;
    // the vignette relates to the corner of the format as in the photo. The camera already does the zoom. From the next image.
    void set_frame_aspect(double aspect);
    // Diagnostics (docs/38 §13): camera counters since the start, images discarded by the ImageReader and changes of the
    // repeating request. Without a lock; frame() reports the change since the last displayed image on a stutter.
    void note_camera(uint64_t dropped, uint64_t requests);

private:
    struct Imported;
    struct FormatPipeline;

    // Failure after vkCreateSwapchainKHR: swapchain_ stays empty, frame() tries again (swapchain_retry_)
    bool create_swapchain(std::string& error);
    void destroy_swapchain();
    // Forget the swapchain including images, views and framebuffers without destroying them (GPU hangs; they are deliberately leaked)
    void forget_swapchain();
    void detach_locked();
    // Wait for the most recently submitted image, at most timeout_ns; false = GPU not finished
    bool wait_frame_locked(uint64_t timeout_ns);
    // Marks the context as lost on VK_ERROR_DEVICE_LOST; true if it is lost
    bool lost(VkResult r) const;
    // Give up the surface without destroying objects that the hanging GPU still uses
    void abandon_locked();
    // GPU free: no image is running and all fences of abandoned images are signaled (destroys them in the process); never waits
    bool gpu_idle_locked();
    bool create_render_pass(std::string& error);
    FormatPipeline* pipeline_for(AHardwareBuffer* buffer, std::string& error);
    Imported* import(AHardwareBuffer* buffer, FormatPipeline& fp, std::string& error);
    void clear_imports();
    void release_import(Imported* im);
    void clear_pipelines();
    bool create_pipeline(VkPipelineLayout layout, VkShaderModule frag, VkPipeline& out, std::string& error,
                         bool blend = false, const VkSpecializationInfo* spec = nullptr);
    void clear_fading();
    // Film pipeline of the format ready? Otherwise it is compiled in the background (several seconds without a cache, the
    // viewfinder shows the camera image without film in the meantime). error only for a real error; after one the
    // format stays without film pipeline until the next set_film.
    bool film_pipeline_ready(FormatPipeline& fp, std::string& error);
    // Film pipeline for the modules that are on (docs/49 MOD-14): the one specialized to on once it is built, otherwise
    // the generic film pipeline; starts the build for on in the background (about 1 s for a new set on the Pixel).
    VkPipeline film_pipeline_for(FormatPipeline& fp, const std::array<VkBool32, preview::kModuleHookCount>& on);
    // Create the prepasses of a new film outside mutex_ (rebake without stutter, docs/38 §13)
    void prepare_extras(preview::FilmExtras& extras);
    // Set layout of the most recently drawn camera format (belongs to pipelines_); generation counts clear_pipelines.
    // warm_mutex_ holds up clear_pipelines while prepare_extras creates pipelines with this layout.
    VkDescriptorSetLayout last_set_layout_ = VK_NULL_HANDLE;
    std::atomic<uint64_t> pipelines_gen_{0};
    std::mutex warm_mutex_;

    const vk::Context& ctx_;
    mutable std::mutex mutex_;
    ANativeWindow* window_ = nullptr;
    VkSurfaceKHR surface_ = VK_NULL_HANDLE;
    VkSwapchainKHR swapchain_ = VK_NULL_HANDLE;
    VkFormat surface_format_ = VK_FORMAT_UNDEFINED;
    VkExtent2D extent_{};
    bool transform_mismatch_ = false;  // pre-transform != current transform: present returns SUBOPTIMAL on every frame (VF-03)
    int window_w_ = 0, window_h_ = 0;  // window size at the last create_swapchain (VF-01: setFixedSize gives no OUT_OF_DATE)
    std::vector<VkImage> images_;
    std::vector<VkImageView> views_;
    std::vector<VkFramebuffer> framebuffers_;
    VkRenderPass render_pass_ = VK_NULL_HANDLE;
    VkShaderModule vert_ = VK_NULL_HANDLE, frag_ = VK_NULL_HANDLE;
    VkCommandPool cmd_pool_ = VK_NULL_HANDLE;
    VkCommandBuffer cmd_ = VK_NULL_HANDLE;
    VkSemaphore acquired_ = VK_NULL_HANDLE, rendered_ = VK_NULL_HANDLE;
    VkFence fence_ = VK_NULL_HANDLE;
    bool in_flight_ = false;  // fence_ belongs to submitted work whose end is not yet confirmed
    std::vector<VkFence> abandoned_fences_;  // fences of hanging images from abandon_locked until they signal
    std::chrono::steady_clock::time_point stuck_since_{};  // GPU not finished since here; empty = all good
    bool stuck_long_ = false;
    VkDescriptorPool descriptor_pool_ = VK_NULL_HANDLE;
    std::vector<FormatPipeline*> pipelines_;
    // Set layout of all films (set 1 of the film pipeline): the viewfinder holds it so the film pipelines of the formats fit
    // every later film (same layout including sampler), even if no film is set in between.
    std::shared_ptr<const preview::FilmSetLayout> film_set_layout_;
    std::vector<Imported*> imports_;
    Geometry geometry_{};
    Stats stats_{};
    // Copy for stats() under its own lock (docs/38 §13); call publish_stats() under mutex_
    mutable std::mutex stats_mutex_;
    Stats stats_pub_{};
    void publish_stats();
    void publish_exposures();  // exposure_count_ from the state under mutex_; call under mutex_ after every change
    int64_t last_timestamp_ = 0;
    PFN_vkGetAndroidHardwareBufferPropertiesANDROID get_ahb_properties_ = nullptr;
    std::unique_ptr<preview::FilmPass> film_;
    std::unique_ptr<preview::FilmExtras> extras_;  // light sources, halation, Mackie lines, adjacency effects
    preview::ViewBokehParams bokeh_;                // bokeh in the viewfinder; on = false: off
    // The bokeh part belongs to the viewfinder: survives film changes and rebaking (pipelines, kernels, depth stay); if only
    // the prepass changes, ViewBokeh::prepare sets the references anew (bind_views). The old film crossfades without bokeh.
#if NLG_BOKEH
    std::unique_ptr<preview::ViewBokeh> view_bokeh_;
#endif
    std::unique_ptr<preview::MultiExposure> multi_;  // ghost image; survives film changes
    // Timing per frame (docs/32 §3): CPU recording, wait times and GPU time per section (Vulkan timestamps)
    struct Timing;
    std::unique_ptr<Timing> timing_;
    bool ghost_capture_ = false, ghost_clear_ = false;
    AHardwareBuffer* ghost_buffer_ = nullptr;
    bool ghost_load_ = false, ghost_used_ = false;
    std::atomic<int> exposure_count_{0};  // for exposure_count() without mutex_
    std::unique_ptr<FrameMeter> meter_;
    Retry meter_retry_{5'000'000'000};  // after a meter error a new meter at the earliest after 5 s or at a camera start
    std::atomic<double> meter_value_{0.0};
    std::atomic<double> lift_need_{0.0};  // lift_.need() for lift_need() without mutex_
    DisplayLift lift_;      // global lift (docs/22 §6)
    int64_t lift_ts_ = 0;   // timestamp of the last meter value for smoothing
    // Longer exposure of a plate in low light (module input dim_ev): grid of the last metered frame with the camera
    // calibration, its shift to the light of the photo (PlateDim::light_ev) and the smoothed value
    develop::LightGrid light_;
    double light_ev_ = 0.0;
    PlateDim plate_dim_;
    int64_t plate_ts_ = 0;
    void store_light();                                                     // light_ from the meter
    void apply_plate(const preview::FilmSettings& s, int64_t timestamp_ns);  // input dim_ev of film_
    // Exposure per frame (docs/22 §6)
    // protects frame_exposures_; mutex_ is held in frame() for up to 0.7 s and blocked the camera thread
    mutable std::mutex exposures_mutex_;
    ExposureLog frame_exposures_;
    preview::ModuleInputStore module_inputs_;  // inputs of the modules set by the caller (across film changes)
    // Start (docs/07): black instead of the raw image until the film is ready (at most kStartupHoldNs)
    bool film_requested_ = false, startup_done_ = false;
    int64_t startup_ns_ = 0;
    int64_t film_wait_ns_ = 0;  // since when the film has been waiting (pipeline being compiled), 0 = not; see kFilmWaitNs
    // Camera calibration (docs/22 §6.1): grids of the viewfinder of the last 32 frames with timestamp, so the raw grid
    // (arrives later from another thread) matches the same frame
    std::mutex calib_mutex_;
    bool calib_on_ = false;  // store only after the first raw grid
    int calib_w_ = 0, calib_h_ = 0;
    std::deque<std::pair<int64_t, std::vector<float>>> calib_hist_;
    CameraCalib calib_;
    int64_t calib_frame_ts_ = 0;  // timestamp of the last frame, for the step size of CameraCalib::step
    void calib_store(int64_t timestamp_ns);  // remember the grid of the metering target of this frame
    void calib_apply(int64_t timestamp_ns);  // advance the curve one step and give it to the film
    FrameExposure exposure_for(int64_t timestamp_ns, bool& exact) const;
    // Diagnostics: frames in the 5 s window and those with exposure exactly for the frame
    uint32_t exposure_frames_ = 0, exposure_exact_frames_ = 0;
    std::atomic<bool> camera_start_{false};  // set by calib_reset, taken over by frame()
    Retry swapchain_retry_{1'000'000'000};  // new swapchain after a failure at most once per second
    double detect_hz_ = 0.0;
    bool detect_wanted_ = false;  // the app polled take_detect_frame without getting an image (VF-04)
    int detect_n_ = 0;            // images for detection drawn in the current 5 s window (log)
    // Depth of the scene (set_scene_depth, under mutex_): generation counts every change; film_depth_generation_ is the
    // one the current film has (0 = none yet, set_film resets it)
    std::vector<float> scene_depth_;
    int scene_depth_w_ = 0, scene_depth_h_ = 0;
    uint32_t scene_depth_generation_ = 0, film_depth_generation_ = 0;
    // Own short lock (after mutex_ if both): set_film_settings/film_settings do not wait for a frame; frame() copies them
    mutable std::mutex settings_mutex_;
    preview::FilmSettings film_settings_{};
    std::atomic<bool> hq_{true};  // HQ preview (set_hq_preview), frame() gives it to the prepasses; film_settings_ stays untrimmed
    std::atomic<double> frame_aspect_{0.0};  // format (set_frame_aspect), 0 = whole camera image
    // Stutter diagnostics (docs/38 §13): events since the last displayed image (FrameEvent), time
    // (steady_clock) and camera timestamp of the last present, camera counter values at the last present
    uint32_t events_ = 0;
    int64_t last_present_ns_ = 0, last_present_ts_ = 0;
    uint64_t seen_dropped_ = 0, seen_requests_ = 0;
    std::atomic<uint64_t> cam_dropped_{0}, cam_requests_{0};
    GapThrottle gap_throttle_;
    PaceMeter pace_;  // pace of the viewfinder against that of the camera (quality control)
    // Most recently drawn prepasses (film, size, camera format) and counter for skipping during a development
    const preview::FilmExtras* extras_drawn_ = nullptr;
    uint32_t extras_w_ = 0, extras_h_ = 0, extras_light_ = 0;
    VkDescriptorSetLayout extras_layout_ = VK_NULL_HANDLE;

    // Crossfade on a film change (07 §6): the previous film stays briefly and is laid over the new one
    // with decreasing opacity. Two film passes only for the duration of the crossfade; both with the
    // film pipeline of the format (blending via the blend constant), only with the descriptor set of the previous film.
    struct Fading {
        std::unique_ptr<preview::FilmPass> film;
        std::unique_ptr<preview::FilmExtras> extras;
        preview::FilmSettings settings{};
        int64_t start_ns = 0;
        int frames = 0;
    };
    std::unique_ptr<Fading> fading_;
};

}  // namespace nlg::viewfinder
