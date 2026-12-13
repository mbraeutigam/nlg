// Film preview on the GPU (docs/12 M2): tables as textures, uniform values, descriptor set 1 for
// shaders/film.frag. Set 0 (input image) belongs to the caller: viewfinder (camera buffer with YCbCr sampler) or
// offscreen renderer (test image).
#pragma once

#include <vulkan/vulkan.h>

#include <array>
#include <limits>
#include <cstdint>
#include <memory>
#include <string>
#include <vector>

#include "film/module.h"
#include "film/tables.h"
#include "vk/context.h"
#include "vk/resources.h"

namespace nlg::preview {

struct FilmSettings {
    // Controls (live values of all modules) in the order of the control table, generated from modules/*/module.yaml
#include "film/gen/film_settings_params.inc"
    // No controls: set by the caller
    bool camera_input = false;   // input sRGB-encoded (camera) instead of scene XYZ
    bool encode_srgb = false;    // output sRGB-encoded (display) instead of linear
    uint32_t frame = 0;          // frame number for new grains per frame
    float um_per_px = 0.0f;      // pixel size of the output on the film (0 = as baked)
    // Image region (format, zoom) as a fraction of the input width and height, centered; reference of the vignette
    // (corner of the region = corner of the image, docs/34). 1 = whole input image. Set by the caller like um_per_px, not a control.
    float frame_w = 1.0f, frame_h = 1.0f;
    // Position in the output image → position in the input image (both 0 … 1): p = (m[0] s + m[1] t + m[2], m[3] s + m[4] t + m[5]).
    // The viewfinder turns the camera image for the screen and mirrors the front camera; a photo keeps the identity.
    std::array<float, 6> out_to_in{1.0f, 0.0f, 0.0f, 0.0f, 1.0f, 0.0f};
};

// Descriptor set layout of the film shader (set 1) including the fixed linear sampler. The same for all films and outputs
// (missing tables and textures have placeholders), hence created only once per device and shared: pipelines against
// this layout fit every FilmPass, a film change only swaps the descriptor set. Lives as long as a FilmPass
// or another holder (viewfinder) has a reference.
class FilmSetLayout {
public:
    static std::shared_ptr<const FilmSetLayout> acquire(const vk::Context& ctx, std::string& error);
    ~FilmSetLayout();
    FilmSetLayout(const FilmSetLayout&) = delete;
    FilmSetLayout& operator=(const FilmSetLayout&) = delete;
    VkDescriptorSetLayout layout() const { return layout_; }
    VkSampler sampler() const { return linear_; }

private:
    FilmSetLayout() = default;
    VkDevice device_ = VK_NULL_HANDLE;
    VkSampler linear_ = VK_NULL_HANDLE;
    VkDescriptorSetLayout layout_ = VK_NULL_HANDLE;
};

class FilmPass {
public:
    explicit FilmPass(const vk::Context& ctx) : ctx_(ctx) {}
    ~FilmPass();
    FilmPass(const FilmPass&) = delete;
    FilmPass& operator=(const FilmPass&) = delete;

    // Loads the tables onto the GPU. Takes over default values (push, contrast …) from the manifest.
    bool create(const PreviewTables& tables, std::string& error);
    // Set uniform values (before drawing; no new baking).
    void update(const FilmSettings& s);
    FilmSettings defaults() const;
    const FilmSettings& last_settings() const { return last_; }

    // Bind a texture of a module (binding from module_texture_table, source: prepass or external) and remember its
    // position relative to the output image for the pack function (ModuleFrame::textures). view = VK_NULL_HANDLE
    // releases it: the placeholder is bound again, bound = false, geo = {}. Unknown module, module without such a texture
    // or (without name) with several: message in the log (nlg.film) and false. Takes effect with the next update().
    // The view must match dim (2D/3D, is_3d) and format of the texture in module_texture_table; nobody checks that here
    // (binding in the shader as texture2D or texture3D, placeholder in the format from ModuleTextureInfo).
    bool set_module_texture(const char* module, VkImageView view, const ModuleTextureGeometry& geo);
    // The same for the texture name of the module (modules with several bindable textures); unknown name: false
    bool set_module_texture(const char* module, const char* name, VkImageView view, const ModuleTextureGeometry& geo);
    // Set input input of the module module (module.yaml inputs, ModuleFrame::inputs), exactly n = size values.
    // Unknown module, unknown input or wrong number: message in the log (nlg.film) and false. Takes effect with the
    // next update(); create() sets the defaults from module.yaml.
    bool set_module_inputs(const char* module, const char* input, const float* v, int n);
    // Depth map of the scene for the modules with reads: [scene.depth] (binding 18, scene_depth in film_common.glsl):
    // width × height values of relative inverse depth (1 = near, 0 = far, rows from the top), over the whole input
    // image in its orientation; stored as float16, negative values as 0. depth = nullptr removes it (placeholder −1 =
    // no depth). Uploads at once with its own GPU job and rewrites the descriptor set: call only while no image that
    // uses this pass is running on the GPU. A film change (create) removes the map.
    bool set_scene_depth(const float* depth, int width, int height, std::string& error);
    bool has_scene_depth() const { return scene_depth_; }
    // Inputs of all modules, index kModule_<id> (tests, diagnostics)
    const ModuleInputs& module_inputs(int module) const { return module_in_[size_t(module)]; }
    // Camera calibration of the viewfinder (docs/22 §6.1): correction per brightness step and channel in log2, from
    // log2 Y = lo at spacing step; nullptr turns it off. Must match the step count of CameraCalib::kBins.
    static constexpr int kCamCorrBins = 12;
    void set_camera_correction(const float (*lut)[3], float lo, float step);
    // Strips (12 M3): origin of the currently drawn region in the output image; takes effect with the next update().
    void set_tile_origin(float x, float y) {
        tile_[0] = x;
        tile_[1] = y;
    }
    // Offscreen (photo): uv from the pixel center in the whole image instead of from the triangle, so strips stay bit-identical.
    void set_pixel_uv(bool on) { pixel_uv_ = on; }
    // Output image (size in px, pixel size on the film) for the masks of the creative blocks (docs/13 §7).
    void set_geometry(float width, float height, float um_per_px);

    VkDescriptorSetLayout set_layout() const { return shared_ ? shared_->layout() : VK_NULL_HANDLE; }
    // Shared layout (after create); whoever builds pipelines against it keeps it alive beyond this FilmPass
    const std::shared_ptr<const FilmSetLayout>& shared_layout() const { return shared_; }
    VkDescriptorSet set() const { return set_; }
    VkShaderModule fragment_shader() const { return frag_; }
    // Modules with hooks that the last update() switched on (index kModule_<id>): basis of a pipeline specialized to
    // them (docs/49 MOD-14, constants NLG_ON_<id> in gen/module_decls.glsl)
    const std::array<VkBool32, kModuleHookCount>& modules_on() const { return on_; }
    // Uniforms mod_<id>[0 …] of a module with hooks as the last update() packed them (index kModule_<id>, [0] = on)
    const float* module_uniforms(int module) const {
        return reinterpret_cast<const float*>(&mod_) + size_t(kModuleOnVec4[module]) * 4;
    }
    // SPIR-V of the film shader, for pipelines on another thread (with its own shader module)
    static void fragment_code(const uint32_t*& code, size_t& size);
    static void vertex_code(const unsigned char*& code, size_t& size);  // MOD-14 prototype (bench)
    const PreviewTables& tables() const { return tables_; }

private:
    bool upload(const std::string& name, vk::ImageKind kind, VkFormat format, uint32_t w, uint32_t h, uint32_t d,
                const void* data, size_t bytes, std::string& error);
    bool flush_uploads(std::string& error);  // all uploads of create in one staging buffer and one GPU job
    void destroy();

    const vk::Context& ctx_;
    PreviewTables tables_;
    std::vector<std::pair<std::string, vk::Image>> images_;
    std::vector<std::pair<size_t, std::vector<uint8_t>>> pending_;  // index in images_, texels (until flush_uploads)
    vk::Buffer ubo_;
    std::shared_ptr<const FilmSetLayout> shared_;
    VkSampler linear_ = VK_NULL_HANDLE;  // sampler of shared_
    VkDescriptorPool pool_ = VK_NULL_HANDLE;
    VkDescriptorSet set_ = VK_NULL_HANDLE;
    VkShaderModule frag_ = VK_NULL_HANDLE;
    FilmSettings last_{};
    std::array<VkBool32, kModuleHookCount> on_{};
    ModuleUbo mod_{};
    std::array<ModuleTextureState, kModuleTextureCount> module_tex_{};  // Index kModuleTex_<id>_<name>
    std::array<ModuleInputs, kModuleCount> module_in_{};    // Index kModule_<id>
    std::array<ModuleCache, kModuleCount> module_cache_{};  // Index kModule_<id>
    float geo_[3]{};
    float tile_[2]{};
    bool pixel_uv_ = false;
    bool scene_depth_ = false;  // depth map of the scene bound (set_scene_depth)
    bool cam_corr_on_ = false;  // camera calibration applied
    float cam_corr_[kCamCorrBins][3]{};
    float cam_corr_lo_ = 0.0f, cam_corr_step_ = 1.0f;
    void bind(uint32_t binding, VkImageView view);
};

// Specialization of the film shader to a set of modules (docs/49 MOD-14): NLG_ON_<id> = on[kModule_<id>].
// info points into this object; keep it alive until the pipeline is created.
struct ModuleSpecialization {
    explicit ModuleSpecialization(const std::array<VkBool32, kModuleHookCount>& v);
    ModuleSpecialization(const ModuleSpecialization&) = delete;
    ModuleSpecialization& operator=(const ModuleSpecialization&) = delete;
    std::array<VkBool32, kModuleHookCount> on;
    std::array<VkSpecializationMapEntry, kModuleHookCount> entries{};
    VkSpecializationInfo info{};
};

// Inputs of the modules set by the caller (FilmPass::set_module_inputs by name), remembered for a new
// FilmPass: viewfinder (film change) and development space (new look) set them again after create() with it.
class ModuleInputStore {
public:
    // Remembers the values; unknown module, unknown input, n ≠ size or an input with set_by: engine: message
    // in the log and false (nothing remembered).
    bool set(const char* module, const char* input, const float* v, int n);
    // Sets all remembered inputs in film, in the order of first setting.
    void apply(FilmPass& film) const;

private:
    struct Entry {
        const ModuleInputInfo* info;
        std::vector<float> v;
    };
    std::vector<Entry> entries_;
};

// Offscreen through the film chain (development, development space, parity tests): build once, then per control only
// set uniform values (FilmPass::update), draw and read back.
class OffscreenRenderer {
public:
    OffscreenRenderer(const vk::Context& ctx, FilmPass& pass);
    ~OffscreenRenderer();
    OffscreenRenderer(const OffscreenRenderer&) = delete;
    OffscreenRenderer& operator=(const OffscreenRenderer&) = delete;
    // Strips (12 M3, large images): rows > 0 draws the image in strips of this height (plus margin for
    // adjacency effects and Mackie lines); target and intermediate images then only at strip size. Set before set_input.
    void set_tile_rows(int rows) { tile_rows_ = rows; }
    // Region (development space, zoom): w × h > 0 creates target and readback buffer only at region size (plus margin
    // for adjacency effects); drawing is done with render_region. Set before set_input.
    void set_region(int w, int h) { region_w_ = w; region_h_ = h; }
    // Build the pipeline specialized to the modules that are on when drawing (docs/49 MOD-14), rebuilt when the set
    // changes. Off (default): one generic pipeline with all modules. Tests and benchmarks.
    void set_specialize(bool on) { specialize_ = on; }
    int tile_count() const { return tiles_; }
    // After drawing in strips: height of the target (strip with margin), margin and GPU time per strip
    // (docs/38 §13, round 7)
    int tile_height() const;
    int tile_margin() const;
    const std::vector<double>& stripe_ms() const { return stripe_ms_; }
    // Duration of the last creation of images and pipeline in set_input (diagnostics, docs/38 §13); 0 = nothing created
    double setup_ms() const { return setup_ms_; }
    // Upload scene image (XYZ, float, H×W×3); creates images, pipeline, halation and adjacency effects for a new size.
    bool set_input(const std::vector<float>& xyz, int width, int height, std::string& error);
    // Multiple exposure (docs/13 §4.1): add a further exposure (scene, same size as the input). With the module sequence
    // on (docs/50 #41 to #45) the exposure is a frame of a burst: it is folded with the input into the scene image that the
    // film pass then sees. total: number of all frames with the input (0: this one is the last); only the fold needs it.
    bool add_exposure(const std::vector<float>& xyz, int width, int height, std::string& error, int total = 0);
    void clear_exposures();
    // The exposures were added for other values of the module sequence than the last update() has (also on or off):
    // clear_exposures and add them again. Always false without exposures.
    bool exposures_stale() const;
    // Draw with the most recently set uniform values; result linear (H×W×3).
    bool render(std::vector<float>& out, std::string& error);
    // Draw and deliver sRGB-encoded (H×W×4, 8 bit), without a linear intermediate image; linear optionally in addition.
    bool render_rgba8(std::vector<uint8_t>& rgba, std::vector<float>* linear, std::string& error);
    // Like render_rgba8, but directly into dst (capacity bytes); too small: error "buffer too small" before drawing.
    bool render_rgba8(uint8_t* dst, size_t capacity, std::string& error);
    // Size of the result of render_rgba8 in bytes (width × height × 4); 0 = no input image yet.
    size_t rgba8_size() const;
    // Last result (after render_half) sRGB-encoded, 8 bit; linear optional.
    bool encode_rgba8(std::vector<uint8_t>& rgba, std::vector<float>* linear) const;
    // Draw; data then points to the readback buffer (RGBA fp16, width × height), valid until the next draw.
    bool render_half(const uint16_t*& data, std::string& error);
    // After the last draw: free the input image, the prepass images and the target, keep only the readback buffer
    // (docs/49 DEV-04: less memory while the result is encoded). A later set_input creates them anew.
    void release_gpu_inputs();
    // Draw the region (after set_region) with its top left corner as close to x, y as possible, anchored at the image
    // edge; grain, masks, halation and light leak as in the whole image. rgba: sRGB 8 bit (region size), ox/oy: corner.
    bool render_region_rgba8(int x, int y, std::vector<uint8_t>& rgba, int& ox, int& oy, std::string& error);
    // Like render_region_rgba8, but directly into dst (capacity bytes); too small: "buffer too small" before drawing.
    bool render_region_rgba8(int x, int y, uint8_t* dst, size_t capacity, int& ox, int& oy, std::string& error);

private:
    struct State;
    bool setup(uint32_t w, uint32_t h, std::string& error);
    bool draw(std::string& error);  // result in the readback buffer (RGBA, fp16)
    bool specialize(std::string& error);  // set_specialize: pipeline for the current module set
    void encode_into(uint8_t* rgba) const;  // readback buffer sRGB-encoded into rgba (rgba8_size() bytes)
    const vk::Context& ctx_;
    FilmPass& pass_;
    std::unique_ptr<State> st_;
    int tile_rows_ = 0, tiles_ = 1;
    int region_w_ = 0, region_h_ = 0;
    double setup_ms_ = 0.0;
    bool specialize_ = false;
    std::vector<double> stripe_ms_;
};

// Linear fp16 → sRGB 0 … 255 as float, unrounded (basis for the output with dither); via a table
// of all 65536 fp16 values.
float half_to_srgb255(uint16_t h);
// RGB of an fp16 RGBA pixel → sRGB 0 … 255 (unrounded). Pixels outside 0 … 1 are mapped like the saved file
// (develop::to_output_space: toward grey of the same luminance, Y ≥ 1 white) instead of clipping per channel (DEV-10).
void pixel_srgb255(const uint16_t* px, float out[3]);

// Device limit (spec §5.5): the film shader needs need textures in one stage (kFilmTextureCount), the device allows
// limit (VkPhysicalDeviceLimits::maxPerStageDescriptorSampledImages). If need > limit false and error
// "Film shader needs <need> textures, the device allows <limit>". FilmPass::create calls this before anything else.
bool check_texture_limit(uint32_t need, uint32_t limit, std::string& error);

}  // namespace nlg::preview
