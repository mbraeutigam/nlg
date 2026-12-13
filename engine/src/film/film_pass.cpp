#include "film/film_pass.h"

#include "util/activity.h"  // viewfinder active: yielding between GPU jobs
#include "film/film_settings_convert.h"  // set_setting
#include "develop/output.h"  // encode_srgb
#include "util/parallel.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstring>
#include <mutex>
#include <thread>
#include <functional>

#include <android/log.h>

#include "film_frag.h"        // generated from shaders/film.frag
#include "util/dither.h"
#include "film/film_extras.h"
#include "multi_exposure/prepass/multi_exposure.h"  // OffscreenRenderer binds MultiExposure (Plan 5b, scope cut 4)
#include "film/pack.h"  // float_to_half
#include "film/module.h"  // uniforms and pack functions of the modules
#include "film/passes.h"
#include "viewfinder_vert.h"  // full-screen triangle with affine uv mapping

namespace nlg::preview {
namespace {

struct alignas(16) Ubo {
    float m0[4], m1[4], m2[4];
    float expo[4];
    float recip[4], recip_range[4];
    float shift[4], gain[4], dfog[4], fog[4];
    float d_lo[4], d_hi[4];
    float amax[4];
    float out_kind[4];
    float scan_e_off[4], scan_curve[4];
    float print_off[4], p_lo[4], p_hi[4], p_amax[4];
    float paper[4];   // times 00 and 5 (with automatic and EV), γ hard, γ soft
    float paper2[4];  // D-max, table range of paper_view
    float geo[4];            // output size (px), µm per pixel
    float tile[4];           // strip: origin in the output image
    float strength[4];       // strength of the preset (docs/27)
    float neutral0[4], neutral1[4], neutral2[4];  // Neutral output (docs/45): matrix → sRGB row by row, neutral0.w a
    float cam_corr[12][4];     // Camera calibration (docs/22 §6.1): correction per brightness step, log2 R, G, B
    float cam_corr_range[4];   // x log2 Y of the first step, y spacing, z count, w on (1) / off (0)
    ModuleUbo mod;             // Modules (generated, gen/module_uniforms.h); must remain the last field
};

constexpr float kLog10_2 = 0.30102999566f;

constexpr float kPointLog = 0.025f;
constexpr uint32_t kBindings = 19;
// Fixed textures per binding 1 … 18; nullptr = module slot (kModuleTextureSlots, assigned by the generator to module
// textures). 6 and 7 used to hold the grain bank, 11 halation, 12 adjacency effects, 13 table A with graduated filter,
// 14 the light leak, 15 dodging, 16 the light sources, 17 the Mackie lines, 18 the sum of the multiple exposure.
// lab/tools/gen_modules.py reads this list as text.
constexpr const char* kTextureNames[] = {"a_lut", "a_reach", "d_curves", "b_lut", "recip", nullptr, nullptr,
                                         "c_lut", "print_curves", "paper_view", nullptr, nullptr, nullptr, nullptr,
                                         nullptr, nullptr, nullptr, "depth"};
// Binding of the depth map of the scene (depth_map_t in film_common.glsl); "depth" in images_ is the placeholder −1,
// kSceneDepthImage the uploaded map (set_scene_depth)
constexpr uint32_t kDepthBinding = 18;
constexpr const char* kSceneDepthImage = "depth:scene";
static_assert(sizeof(kTextureNames) / sizeof(kTextureNames[0]) == kBindings - 1, "kTextureNames: one line per binding");
// Are the nullptr entries exactly the module slots (MODULE_TEXTURE_SLOTS in lab/nlglab/modules_schema.py)?
constexpr bool module_slots_match_core() {
    for (uint32_t i = 0; i < kBindings - 1; ++i) {
        bool slot = false;
        for (int k = 0; k < kModuleTextureSlotCount; ++k) slot = slot || kModuleTextureSlots[k] == i + 1;
        if (slot != (kTextureNames[i] == nullptr)) return false;
    }
    return true;
}
static_assert(module_slots_match_core(), "kTextureNames: nullptr exactly at the bindings from kModuleTextureSlots");
// Name of the placeholder or the baked texture of a module in images_
std::string module_texture_key(const ModuleTextureInfo& m) { return std::string("module:") + m.module + "." + m.name; }
// Name of the placeholder of a module slot without a module texture in images_
std::string module_slot_key(uint32_t binding) { return "slot:" + std::to_string(binding); }
// Bytes per texel of the module textures (formats from TEXTURE_FORMATS)
size_t module_texel_bytes(VkFormat f) {
    return f == VK_FORMAT_R16_SFLOAT ? 2 : f == VK_FORMAT_R16G16_SFLOAT ? 4 : 8;
}
// Errors when binding module textures or inputs: in the log instead of silently (R11-3)
void module_error(const std::string& msg) { __android_log_print(ANDROID_LOG_ERROR, "nlg.film", "%s", msg.c_str()); }

}  // namespace

std::shared_ptr<const FilmSetLayout> FilmSetLayout::acquire(const vk::Context& ctx, std::string& error) {
    // At most one layout per device; weak references so it disappears with the last holder
    static std::mutex mutex;
    static std::vector<std::pair<VkDevice, std::weak_ptr<const FilmSetLayout>>> known;
    std::lock_guard<std::mutex> lock(mutex);
    for (auto it = known.begin(); it != known.end();) {
        if (it->first == ctx.device) {
            if (auto shared = it->second.lock()) return shared;
        }
        it = it->second.expired() ? known.erase(it) : it + 1;
    }
    std::shared_ptr<FilmSetLayout> fl(new FilmSetLayout());
    fl->device_ = ctx.device;
    VkSamplerCreateInfo sci{VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO};
    sci.magFilter = sci.minFilter = VK_FILTER_LINEAR;
    sci.mipmapMode = VK_SAMPLER_MIPMAP_MODE_NEAREST;
    sci.addressModeU = sci.addressModeV = sci.addressModeW = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
    sci.maxLod = 0.0f;
    if (vkCreateSampler(ctx.device, &sci, nullptr, &fl->linear_) != VK_SUCCESS) return error = "sampler", nullptr;
    // Textures without a sampler of their own, plus one fixed linear sampler at binding kBindings (film_smp in the shader):
    // Metal allows at most 16 samplers per shader (emulator on the Mac via MoltenVK)
    VkDescriptorSetLayoutBinding binds[kBindings + 1]{};
    binds[0] = {0, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, 1, VK_SHADER_STAGE_FRAGMENT_BIT, nullptr};
    for (uint32_t i = 1; i < kBindings; ++i)
        binds[i] = {i, VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE, 1, VK_SHADER_STAGE_FRAGMENT_BIT, nullptr};
    binds[kBindings] = {kBindings, VK_DESCRIPTOR_TYPE_SAMPLER, 1, VK_SHADER_STAGE_FRAGMENT_BIT, &fl->linear_};
    VkDescriptorSetLayoutCreateInfo dslci{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO};
    dslci.bindingCount = kBindings + 1;
    dslci.pBindings = binds;
    if (vkCreateDescriptorSetLayout(ctx.device, &dslci, nullptr, &fl->layout_) != VK_SUCCESS)
        return error = "descriptor set layout", nullptr;
    known.emplace_back(ctx.device, fl);
    return fl;
}

FilmSetLayout::~FilmSetLayout() {
    if (layout_) vkDestroyDescriptorSetLayout(device_, layout_, nullptr);
    if (linear_) vkDestroySampler(device_, linear_, nullptr);
}

void FilmPass::vertex_code(const unsigned char*& code, size_t& size) {
    code = shader_viewfinder_vert;
    size = shader_viewfinder_vert_size;
}

void FilmPass::fragment_code(const uint32_t*& code, size_t& size) {
    code = reinterpret_cast<const uint32_t*>(shader_film_frag);
    size = shader_film_frag_size;
}


FilmPass::~FilmPass() { destroy(); }

void FilmPass::destroy() {
    // Context already destroyed (the device is gone) or hung (the GPU may still use the objects): leak instead of free
    if (!ctx_.device || ctx_.hung) {
        if (shared_) new std::shared_ptr<const FilmSetLayout>(std::move(shared_));  // deliberately leaked
        return;
    }
    for (auto& [name, im] : images_) vk::destroy_image(ctx_, im);
    images_.clear();
    pending_.clear();
    vk::destroy_buffer(ctx_, ubo_);
    if (pool_) vkDestroyDescriptorPool(ctx_.device, pool_, nullptr);  // before the layout the sets were created against
    if (frag_) vkDestroyShaderModule(ctx_.device, frag_, nullptr);
    pool_ = VK_NULL_HANDLE;
    shared_.reset();
    linear_ = VK_NULL_HANDLE;
    frag_ = VK_NULL_HANDLE;
    set_ = VK_NULL_HANDLE;
}

bool FilmPass::upload(const std::string& name, vk::ImageKind kind, VkFormat format, uint32_t w, uint32_t h, uint32_t d,
                      const void* data, size_t bytes, std::string& error) {
    vk::Image im;
    if (!vk::create_image(ctx_, kind, format, w, h, d, VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT, im,
                          error)) {
        error = name + ": " + error;
        return false;
    }
    images_.emplace_back(name, im);
    const auto* p = static_cast<const uint8_t*>(data);
    pending_.emplace_back(images_.size() - 1, std::vector<uint8_t>(p, p + bytes));
    return true;
}

bool FilmPass::flush_uploads(std::string& error) {
    auto offset = [](size_t o) { return (o + 15) & ~size_t(15); };  // multiple of 4 and of every texel size
    size_t total = 0;
    for (const auto& [i, bytes] : pending_) total = offset(total) + bytes.size();
    vk::Buffer staging;
    if (pending_.empty() || !vk::create_host_buffer(ctx_, total, VK_BUFFER_USAGE_TRANSFER_SRC_BIT, staging, error))
        return pending_.empty();
    vk::JobLabel label("Upload");  // Diagnostics (docs/38 §13): all tables of the film shader in one job
    vk::OneShot shot(ctx_);
    VkCommandBuffer cmd = shot.begin(error);
    bool ok = cmd != VK_NULL_HANDLE;
    for (size_t o = 0, k = 0; ok && k < pending_.size(); ++k) {
        const auto& [i, bytes] = pending_[k];
        const vk::Image& im = images_[i].second;
        o = offset(o);
        std::memcpy(static_cast<uint8_t*>(staging.mapped) + o, bytes.data(), bytes.size());
        vk::transition(cmd, im.image, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, im.layers);
        VkBufferImageCopy region{};
        region.bufferOffset = o;
        region.imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, im.layers};
        region.imageExtent = {im.width, im.height, im.depth};
        vkCmdCopyBufferToImage(cmd, staging.buffer, im.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, &region);
        vk::transition(cmd, im.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                       im.layers);
        o += bytes.size();
    }
    ok = ok && shot.submit_and_wait(error);
    vk::destroy_buffer(ctx_, staging);
    pending_.clear();
    return ok;
}

bool check_texture_limit(uint32_t need, uint32_t limit, std::string& error) {
    if (need <= limit) return true;
    error = "Film shader needs " + std::to_string(need) + " textures, the device allows " + std::to_string(limit);
    return false;
}

bool FilmPass::create(const PreviewTables& t, std::string& error) {
    destroy();
    {
        VkPhysicalDeviceProperties props{};
        vkGetPhysicalDeviceProperties(ctx_.physical, &props);
        if (!check_texture_limit(kFilmTextureCount, props.limits.maxPerStageDescriptorSampledImages, error)) {
            module_error(error);
            return false;
        }
    }
    tables_ = t;
    const uint16_t zero4[4] = {0, 0, 0, 0};
    auto tab = [&](const char* n) { return t.table(n); };
    auto bytes = [](const Table* tb) { return tb->data.size() * 2; };

    const Table* a = tab("a_lut");
    if (!upload("a_lut", vk::ImageKind::Tex3D, VK_FORMAT_R16G16B16A16_SFLOAT, a->shape[3], a->shape[2],
                a->shape[0] * a->shape[1], a->data.data(), bytes(a), error)) return false;
    const Table* r = tab("a_reach");
    if (!upload("a_reach", vk::ImageKind::Tex2D, VK_FORMAT_R16_SFLOAT, r->shape[2], r->shape[0] * r->shape[1], 1,
                r->data.data(), bytes(r), error)) return false;
    const Table* d = tab("d_curves");
    if (!upload("d_curves", vk::ImageKind::Tex2D, VK_FORMAT_R16_SFLOAT, d->shape[1], d->shape[0], 1, d->data.data(),
                bytes(d), error)) return false;
    const Table* b = tab("b_lut");
    if (!upload("b_lut", vk::ImageKind::Tex3D, VK_FORMAT_R16G16B16A16_SFLOAT, b->shape[2], b->shape[1], b->shape[0],
                b->data.data(), bytes(b), error)) return false;
    if (const Table* rc = tab("recip")) {
        if (!upload("recip", vk::ImageKind::Tex2D, VK_FORMAT_R16_SFLOAT, rc->shape[1], rc->shape[0], 1, rc->data.data(),
                    bytes(rc), error)) return false;
    } else if (!upload("recip", vk::ImageKind::Tex2D, VK_FORMAT_R16_SFLOAT, 1, 1, 1, zero4, 2, error)) {
        return false;
    }
    // Bindings 6 and 7 (formerly grain bank) are module slots; the module textures section creates placeholders for them.
    if (const Table* c = tab("c_lut")) {
        if (!upload("c_lut", vk::ImageKind::Tex3D, VK_FORMAT_R16G16B16A16_SFLOAT, c->shape[2], c->shape[1], c->shape[0],
                    c->data.data(), bytes(c), error)) return false;
        const Table* pc = tab("print_curves");
        if (!upload("print_curves", vk::ImageKind::Tex2D, VK_FORMAT_R16_SFLOAT, pc->shape[1], pc->shape[0], 1,
                    pc->data.data(), bytes(pc), error)) return false;
    } else if (const Table* nc = tab("neutral_curves")) {  // neutral output: inversion in the place of the print curves
        if (!upload("c_lut", vk::ImageKind::Tex3D, VK_FORMAT_R16G16B16A16_SFLOAT, 1, 1, 1, zero4, 8, error)) return false;
        if (!upload("print_curves", vk::ImageKind::Tex2D, VK_FORMAT_R16_SFLOAT, nc->shape[1], nc->shape[0], 1,
                    nc->data.data(), bytes(nc), error)) return false;
    } else {
        if (!upload("c_lut", vk::ImageKind::Tex3D, VK_FORMAT_R16G16B16A16_SFLOAT, 1, 1, 1, zero4, 8, error)) return false;
        if (!upload("print_curves", vk::ImageKind::Tex2D, VK_FORMAT_R16_SFLOAT, 1, 1, 1, zero4, 2, error)) return false;
    }

    {  // Depth map of the scene: placeholder −1 (no depth) until set_scene_depth
        const uint16_t minus_one = 0xBC00;  // −1.0 as float16
        if (!upload("depth", vk::ImageKind::Tex2D, VK_FORMAT_R16_SFLOAT, 1, 1, 1, &minus_one, 2, error)) return false;
        scene_depth_ = false;
    }

    if (const Table* pv = tab("paper_view")) {
        if (!upload("paper_view", vk::ImageKind::Tex2D, VK_FORMAT_R16_SFLOAT, pv->shape[1], pv->shape[0], 1,
                    pv->data.data(), bytes(pv), error)) return false;
    } else if (!upload("paper_view", vk::ImageKind::Tex2D, VK_FORMAT_R16_SFLOAT, 1, 1, 1, zero4, 2, error)) {
        return false;
    }

    // Creative blocks (docs/13 §7): graduated filter, light leak and dodging are the modules modules/graduated,
    // light_leak and dodge (baked module textures, section Modules below).
    geo_[0] = static_cast<float>(t.width_px);
    geo_[1] = static_cast<float>(t.height_px);
    geo_[2] = t.um_per_px;

    // Modules: textures and intermediate states start empty, inputs with their defaults (module.yaml inputs)
    module_tex_ = {};
    reset_module_inputs(module_in_.data());
    for (auto& c : module_cache_) c = ModuleCache{};
    int module_tex_count = 0;
    const ModuleTextureInfo* module_tex = module_texture_table(&module_tex_count);
    for (int i = 0; i < module_tex_count; ++i) {
        const ModuleTextureInfo& mt = module_tex[i];
        const vk::ImageKind kind = mt.is_3d ? vk::ImageKind::Tex3D : vk::ImageKind::Tex2D;
        const size_t texel = module_texel_bytes(mt.format);
        if (mt.source == ModuleTextureSource::Baked && mt.bake) {  // baked: from the tables; false = placeholder
            ModuleTextureData data;
            if (mt.bake(t, data)) {
                const size_t want = size_t(data.width) * data.height * data.depth * (texel / 2);
                if (data.width == 0 || data.height == 0 || data.depth == 0 || data.texels.size() != want ||
                    (!mt.is_3d && data.depth != 1)) {
                    error = std::string("Module ") + mt.module + "." + mt.name + ": baked texture does not fit";
                    return false;
                }
                if (!upload(module_texture_key(mt), kind, mt.format, data.width, data.height, data.depth,
                            data.texels.data(), data.texels.size() * 2, error)) return false;
                module_tex_[size_t(i)] = {true, {1.0f, float(data.width), float(data.height), 0.0f, 0.0f}};
                continue;
            }
        }
        // Placeholder (1 × 1 or 1 × 1 × 1, null) until the first output of the prepass or the caller
        if (!upload(module_texture_key(mt), kind, mt.format, 1, 1, 1, zero4, texel, error)) return false;
    }
    for (int k = 0; k < kModuleTextureSlotCount; ++k) {  // module slots without a module texture
        bool used = false;
        for (int i = 0; i < module_tex_count; ++i) used = used || module_tex[i].binding == kModuleTextureSlots[k];
        if (!used && !upload(module_slot_key(kModuleTextureSlots[k]), vk::ImageKind::Tex2D, VK_FORMAT_R16_SFLOAT, 1, 1,
                             1, zero4, 2, error)) return false;
    }
    if (!flush_uploads(error)) return false;

    shared_ = FilmSetLayout::acquire(ctx_, error);
    if (!shared_) return false;
    linear_ = shared_->sampler();

    if (!vk::create_host_buffer(ctx_, sizeof(Ubo), VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT, ubo_, error)) return false;

    VkDescriptorPoolSize sizes[3] = {{VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, 1},
                                     {VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE, kBindings - 1},
                                     {VK_DESCRIPTOR_TYPE_SAMPLER, 1}};
    VkDescriptorPoolCreateInfo dpci{VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO};
    dpci.maxSets = 1;
    dpci.poolSizeCount = 3;
    dpci.pPoolSizes = sizes;
    if (vkCreateDescriptorPool(ctx_.device, &dpci, nullptr, &pool_) != VK_SUCCESS) return error = "descriptor pool", false;
    VkDescriptorSetAllocateInfo dsai{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO};
    dsai.descriptorPool = pool_;
    dsai.descriptorSetCount = 1;
    const VkDescriptorSetLayout set_layout = shared_->layout();
    dsai.pSetLayouts = &set_layout;
    if (vkAllocateDescriptorSets(ctx_.device, &dsai, &set_) != VK_SUCCESS) return error = "descriptor set", false;

    VkDescriptorBufferInfo dbi{ubo_.buffer, 0, sizeof(Ubo)};
    VkDescriptorImageInfo infos[kBindings - 1]{};
    VkWriteDescriptorSet writes[kBindings]{};
    writes[0] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET};
    writes[0].dstSet = set_;
    writes[0].dstBinding = 0;
    writes[0].descriptorCount = 1;
    writes[0].descriptorType = VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER;
    writes[0].pBufferInfo = &dbi;
    for (uint32_t i = 0; i < kBindings - 1; ++i) {
        std::string want = kTextureNames[i] ? kTextureNames[i] : module_slot_key(i + 1);
        for (int k = 0; k < module_tex_count; ++k)
            if (module_tex[k].binding == i + 1) want = module_texture_key(module_tex[k]);
        const vk::Image* im = nullptr;
        for (auto& [name, image] : images_)
            if (name == want) im = &image;
        if (!im) return error = "Film: no texture for binding " + std::to_string(i + 1), false;
        infos[i] = {linear_, im->view,
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
        writes[i + 1] = {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET};
        writes[i + 1].dstSet = set_;
        writes[i + 1].dstBinding = i + 1;
        writes[i + 1].descriptorCount = 1;
        writes[i + 1].descriptorType = VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE;
        writes[i + 1].pImageInfo = &infos[i];
    }
    vkUpdateDescriptorSets(ctx_.device, kBindings, writes, 0, nullptr);

    if (!make_module(ctx_, shader_film_frag, shader_film_frag_size, frag_, error)) return false;
    update(defaults());
    return true;
}

bool FilmPass::set_module_texture(const char* module, VkImageView view, const ModuleTextureGeometry& geo) {
    return set_module_texture(module, nullptr, view, geo);
}

bool FilmPass::set_module_texture(const char* module, const char* name, VkImageView view,
                                  const ModuleTextureGeometry& geo) {
    const std::string who = std::string(module ? module : "(null)") + (name ? std::string(".") + name : "");
    int n = 0;
    const ModuleTextureInfo* tab = module_texture_table(&n);
    int found = -1, matches = 0;
    for (int i = 0; i < n && module; ++i) {
        // baked textures are loaded by create(); only textures from the prepass or the caller can be bound
        if (std::strcmp(tab[i].module, module) != 0 || tab[i].source == ModuleTextureSource::Baked) continue;
        if (name && std::strcmp(tab[i].name, name) != 0) continue;
        if (matches++ == 0) found = i;
    }
    if (found < 0) {
        module_error("set_module_texture: " + who + ": no module with this texture (prepass or external)");
        return false;
    }
    if (matches > 1) {
        module_error("set_module_texture: " + who + ": several textures, specify the name");
        return false;
    }
    if (!set_) {
        module_error("set_module_texture: " + who + ": before create()");
        return false;
    }
    const ModuleTextureInfo& mt = tab[found];
    if (view == VK_NULL_HANDLE) {  // release: bind the placeholder again so no freed view stays in the set
        for (auto& [key, image] : images_)
            if (key == module_texture_key(mt)) bind(mt.binding, image.view);
        module_tex_[size_t(found)] = {};
        return true;
    }
    bind(mt.binding, view);
    module_tex_[size_t(found)] = {true, geo};
    return true;
}

const ModuleInputInfo* find_module_input(const char* module, const char* input) {
    int count = 0;
    const ModuleInputInfo* tab = module_input_table(&count);
    for (int i = 0; i < count && module && input; ++i)
        if (std::strcmp(tab[i].module_id, module) == 0 && std::strcmp(tab[i].name, input) == 0) return &tab[i];
    return nullptr;
}

void reset_module_inputs(ModuleInputs* inputs) {
    for (int m = 0; m < kModuleCount; ++m) inputs[m] = ModuleInputs{};
    int count = 0;
    const ModuleInputInfo* tab = module_input_table(&count);
    for (int i = 0; i < count; ++i)
        std::copy(tab[i].defaults, tab[i].defaults + tab[i].size, inputs[tab[i].module].v + tab[i].first);
}

bool FilmPass::set_module_inputs(const char* module, const char* input, const float* v, int n) {
    // Build the name for messages only in the error case (the viewfinder calls this every frame)
    auto who = [&] { return std::string(module ? module : "(null)") + "." + (input ? input : "(null)"); };
    int count = 0;
    const ModuleInfo* mods = module_table(&count);
    bool known = false;
    for (int i = 0; i < count && module; ++i) known = known || std::strcmp(mods[i].id, module) == 0;
    if (!known) {
        module_error("set_module_inputs: " + who() + ": unknown module");
        return false;
    }
    const ModuleInputInfo* in = find_module_input(module, input);
    if (!in) {
        module_error("set_module_inputs: " + who() + ": unknown input");
        return false;
    }
    if (n != in->size || !v) {
        module_error("set_module_inputs: " + who() + ": " + std::to_string(n) + " values, expected " +
                     std::to_string(in->size));
        return false;
    }
    std::copy(v, v + n, module_in_[size_t(in->module)].v + in->first);
    return true;
}

bool ModuleInputStore::set(const char* module, const char* input, const float* v, int n) {
    const ModuleInputInfo* in = find_module_input(module, input);
    if (!in || n != in->size || !v) {
        const std::string who = std::string(module ? module : "(null)") + "." + (input ? input : "(null)");
        module_error("set_module_inputs: " + who +
                     (in ? ": " + std::to_string(n) + " values, expected " + std::to_string(in->size)
                         : std::string(": unknown module or unknown input")));
        return false;
    }
    if (in->set_by_engine) {  // module.yaml set_by: engine (e.g. multi_exposure.count): not via the public API
        module_error(std::string("set_module_inputs: ") + in->module_id + "." + in->name + ": set by the engine itself");
        return false;
    }
    for (Entry& e : entries_)
        if (e.info == in) {
            e.v.assign(v, v + n);
            return true;
        }
    entries_.push_back({in, std::vector<float>(v, v + n)});
    return true;
}

void ModuleInputStore::apply(FilmPass& film) const {
    for (const Entry& e : entries_) film.set_module_inputs(e.info->module_id, e.info->name, e.v.data(), e.info->size);
}

bool FilmPass::set_scene_depth(const float* depth, int width, int height, std::string& error) {
    if (!set_) return error = "set_scene_depth: before create()", false;
    // The old map goes only after the new binding: drop it from images_ (pending_ is empty outside create)
    auto drop_old = [&] {
        for (auto it = images_.begin(); it != images_.end(); ++it) {
            if (it->first != kSceneDepthImage) continue;
            vk::destroy_image(ctx_, it->second);
            images_.erase(it);
            return;
        }
    };
    if (!depth || width <= 0 || height <= 0) {
        for (auto& [name, image] : images_)
            if (name == "depth") bind(kDepthBinding, image.view);
        drop_old();
        scene_depth_ = false;
        return true;
    }
    std::vector<uint16_t> half(size_t(width) * size_t(height));
    for (size_t i = 0; i < half.size(); ++i) half[i] = float_to_half(depth[i] > 0.0f ? depth[i] : 0.0f);  // NaN as 0
    // Upload under a temporary name, so that the old map stays bound until the new one is complete
    const char* fresh = "depth:new";
    if (!upload(fresh, vk::ImageKind::Tex2D, VK_FORMAT_R16_SFLOAT, uint32_t(width), uint32_t(height), 1, half.data(),
                half.size() * 2, error) ||
        !flush_uploads(error)) {
        for (auto it = images_.begin(); it != images_.end(); ++it)
            if (it->first == fresh) {
                vk::destroy_image(ctx_, it->second);
                images_.erase(it);
                break;
            }
        pending_.clear();
        return false;
    }
    drop_old();
    for (auto& [name, image] : images_)
        if (name == fresh) {
            name = kSceneDepthImage;
            bind(kDepthBinding, image.view);
        }
    scene_depth_ = true;
    return true;
}

void FilmPass::bind(uint32_t binding, VkImageView view) {
    VkDescriptorImageInfo info{linear_, view, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
    VkWriteDescriptorSet w{VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET};
    w.dstSet = set_;
    w.dstBinding = binding;
    w.descriptorCount = 1;
    w.descriptorType = VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE;
    w.pImageInfo = &info;
    vkUpdateDescriptorSets(ctx_.device, 1, &w, 0, nullptr);
}

void FilmPass::set_geometry(float width, float height, float um_per_px) {
    geo_[0] = width;
    geo_[1] = height;
    geo_[2] = um_per_px;
}

FilmSettings FilmPass::defaults() const {
    FilmSettings s;
    s.push = tables_.push;
    s.contrast = tables_.contrast;
    s.brightness_ev = tables_.brightness_ev;
    s.filtration_cc = tables_.filtration_cc;
    s.printer_points = tables_.printer_points;
    // Factory settings of the preset (disabled steps, lateral CA, bloom …); names checked when baking
    for (const auto& [name, value] : tables_.setting_defaults) core::set_setting(s, name, value);
    return s;
}

void FilmPass::update(const FilmSettings& s) {
    last_ = s;
    const PreviewTables& t = tables_;
    Ubo u{};
    // Camera image (viewfinder): already calibrated by the image processor, so without a second light adjustment
    const auto& m = s.camera_input && t.has_camera_to_model ? t.camera_to_model_rgb : t.scene_to_model_rgb;
    for (int c = 0; c < 3; ++c) {
        u.m0[c] = m[c];
        u.m1[c] = m[3 + c];
        u.m2[c] = m[6 + c];
    }
    u.expo[0] = t.s_min;
    u.expo[1] = std::log10(t.h_white) + s.ev * kLog10_2;
    u.expo[2] = s.camera_input ? 1.0f : 0.0f;
    u.expo[3] = s.encode_srgb ? 1.0f : 0.0f;
    u.strength[0] = std::clamp(s.strength, 0.0f, 2.0f);  // above 100%: look amplified
    // Color crossover, lens, highlights, split toning, matte and wave N2 (fading, paper, dust) are packed by the
    // modules crossover, lateral_ca, misregister, fringe, vignette, highlights, split_tone, matte, aging,
    // paper_texture and dust.
    if (t.has_reciprocity && t.recip_amount > 0) {
        u.recip[0] = 1.0f;
        u.recip[1] = t.recip_amount;
        u.recip[2] = std::log10(t.recip_time_s);
        u.recip[3] = std::log10(t.recip_ref_s);
        u.recip_range[0] = t.recip_log_e_range[0];
        u.recip_range[1] = t.recip_log_e_range[1];
    }
    std::array<float, 3> shift{}, gain{}, dfog{};
    push_values(t, s.push, shift, gain, dfog);
    for (int i = 0; i < 3; ++i) {
        u.shift[i] = shift[i];
        u.gain[i] = gain[i] * s.contrast;
        u.dfog[i] = dfog[i];
        u.fog[i] = t.fog[i];
        u.d_lo[i] = t.d_range[i][0];
        u.d_hi[i] = t.d_range[i][1];
        u.amax[i] = t.amount_max[i];
        // Slide: color filter in the light of the light table or projector (warmth), as a factor per channel
        u.scan_e_off[i] = t.kind == OutputKind::Projection || t.kind == OutputKind::Neutral
                              ? std::pow(10.0f, 0.01f * s.filtration_cc[i])
                          : (t.scan_gamma[i] > 0 ? 0.01f * s.filtration_cc[i] / t.scan_gamma[i] : 0.0f) +
                            s.brightness_ev * kLog10_2;
        u.print_off[i] = s.printer_points[i] * kPointLog;
        u.p_lo[i] = t.print_log_e_range[i][0];
        u.p_hi[i] = t.print_log_e_range[i][1];
        u.p_amax[i] = t.print_amount_max[i];
    }
    u.out_kind[0] = t.kind == OutputKind::Scan ? 0.0f : t.kind == OutputKind::Projection ? 1.0f
                    : t.kind == OutputKind::Print ? 2.0f : t.kind == OutputKind::Paper ? 3.0f : 4.0f;
    if (t.kind == OutputKind::Neutral) {  // matrix relative exposure → sRGB, a = g / (1 − g) of the tone curve
        float* rows[3] = {u.neutral0, u.neutral1, u.neutral2};
        for (int r = 0; r < 3; ++r)
            for (int c = 0; c < 3; ++c) rows[r][c] = t.neutral_to_rgb[size_t(r * 3 + c)];
        const float g = std::clamp(t.neutral_mid_grey, 0.01f, 0.9f);
        u.neutral0[3] = g / (1.0f - g);
        u.neutral1[3] = t.neutral_contrast;  // γ of the tone curve (toneContrast)
    }
    if (t.kind == OutputKind::Paper) {
        const float k = t.paper_auto_scale * std::exp2(t.paper_exposure_ev);
        u.paper[0] = t.paper_times[0] * k;
        u.paper[1] = t.paper_times[1] * k;
        u.paper[2] = t.paper_gamma_hard;
        u.paper[3] = t.paper_gamma_soft;
        u.paper2[0] = t.paper_dmax * (1.0f - 0.1f * s.shadows);  // shadows: paper D-max
        u.paper2[1] = t.paper_density_max;
    }
    u.out_kind[1] = std::exp2(s.brightness_ev);
    // Shadows (09 §4.4): black point as in the lab – stray light of the projection or black density of the scanner
    u.out_kind[2] = std::max(0.0f, t.flare + 0.004f * s.shadows);
    u.scan_curve[0] = t.black_density * (1.0f - 0.15f * s.shadows);
    u.scan_curve[1] = t.curve_k;
    u.scan_curve[2] = t.curve_e0;
    u.scan_e_off[3] = t.hue_spread;
    u.scan_curve[3] = t.hue_keep;  // hue preserved (film_common.glsl keep_hue)
    for (int i = 0; i < 3; ++i) u.geo[i] = geo_[i];
    u.tile[0] = tile_[0];
    u.tile[1] = tile_[1];
    u.tile[2] = pixel_uv_ ? 1.0f : 0.0f;
    if (cam_corr_on_) {
        for (int b = 0; b < kCamCorrBins; ++b)
            for (int c = 0; c < 3; ++c) u.cam_corr[b][c] = cam_corr_[b][c];
        u.cam_corr_range[0] = cam_corr_lo_;
        u.cam_corr_range[1] = cam_corr_step_;
        u.cam_corr_range[2] = float(kCamCorrBins);
        u.cam_corr_range[3] = 1.0f;
    }
    const ModuleFrame frame{s.frame_w, s.frame_h, s.camera_input, s.um_per_px > 0 ? s.um_per_px : t.um_per_px, &t,
                            module_tex_.data(), module_in_.data(), module_cache_.data(), s.out_to_in};
    pack_modules(s, frame, u.mod);
    const auto* mod = reinterpret_cast<const float*>(&u.mod);
    for (int k = 0; k < kModuleHookCount; ++k) on_[size_t(k)] = mod[kModuleOnVec4[k] * 4] > 0.5f ? VK_TRUE : VK_FALSE;
    mod_ = u.mod;
    std::memcpy(ubo_.mapped, &u, sizeof u);
}

ModuleSpecialization::ModuleSpecialization(const std::array<VkBool32, kModuleHookCount>& v) : on(v) {
    for (uint32_t k = 0; k < uint32_t(kModuleHookCount); ++k)
        entries[k] = {k, uint32_t(k * sizeof(VkBool32)), sizeof(VkBool32)};
    info = {uint32_t(kModuleHookCount), entries.data(), sizeof on, on.data()};
}

// Camera calibration: lut = kCamCorrBins rows (log2 R, G, B), from log2 Y = lo at spacing step; nullptr = off.
void FilmPass::set_camera_correction(const float (*lut)[3], float lo, float step) {
    cam_corr_on_ = lut != nullptr;
    if (!lut) return;
    for (int b = 0; b < kCamCorrBins; ++b)
        for (int c = 0; c < 3; ++c) cam_corr_[b][c] = lut[b][c];
    cam_corr_lo_ = lo;
    cam_corr_step_ = step;
}

// ---------------------------------------------------------------------------------------------------------
// Offscreen renderer for parity tests

namespace {

struct Offscreen {
    const vk::Context& ctx;
    vk::Image input, target;
    vk::Buffer readback;
    VkSampler sampler = VK_NULL_HANDLE;
    VkDescriptorSetLayout set0_layout = VK_NULL_HANDLE;
    VkDescriptorPool pool = VK_NULL_HANDLE;
    VkRenderPass render_pass = VK_NULL_HANDLE;
    VkFramebuffer framebuffer = VK_NULL_HANDLE;
    VkPipelineLayout layout = VK_NULL_HANDLE;
    VkPipeline pipeline = VK_NULL_HANDLE;
    VkShaderModule vert = VK_NULL_HANDLE;

    explicit Offscreen(const vk::Context& c) : ctx(c) {}
    // Set 0 for an image that is read as the scene
    bool scene_set(VkImageView view, VkDescriptorSet& set) const {
        VkDescriptorSetAllocateInfo dsai{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO};
        dsai.descriptorPool = pool;
        dsai.descriptorSetCount = 1;
        dsai.pSetLayouts = &set0_layout;
        if (vkAllocateDescriptorSets(ctx.device, &dsai, &set) != VK_SUCCESS) return false;
        VkDescriptorImageInfo dii{sampler, view, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
        VkWriteDescriptorSet wds{VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET};
        wds.dstSet = set;
        wds.descriptorCount = 1;
        wds.descriptorType = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
        wds.pImageInfo = &dii;
        vkUpdateDescriptorSets(ctx.device, 1, &wds, 0, nullptr);
        return true;
    }
    ~Offscreen() {
        if (ctx.hung) return;  // the GPU may still use the objects: leak (vk::Context::hung)
        VkDevice d = ctx.device;
        if (pipeline) vkDestroyPipeline(d, pipeline, nullptr);
        if (layout) vkDestroyPipelineLayout(d, layout, nullptr);
        if (framebuffer) vkDestroyFramebuffer(d, framebuffer, nullptr);
        if (render_pass) vkDestroyRenderPass(d, render_pass, nullptr);
        if (pool) vkDestroyDescriptorPool(d, pool, nullptr);
        if (set0_layout) vkDestroyDescriptorSetLayout(d, set0_layout, nullptr);
        if (sampler) vkDestroySampler(d, sampler, nullptr);
        if (vert) vkDestroyShaderModule(d, vert, nullptr);
        vk::destroy_buffer(ctx, readback);
        vk::destroy_image(ctx, target);
        vk::destroy_image(ctx, input);
    }
};

}  // namespace

namespace {
// Wait at most this long for the next viewfinder image before a GPU job (about one image at 30 fps)
constexpr int64_t kYieldNs = 34'000'000;
}  // namespace

struct OffscreenRenderer::State {
    State(const vk::Context& c, FilmPass& p) : pass(p), o(c) {}
    ~State() {
        // Unbind the sum from the film pass first: the pass can outlive this renderer (one pass for several renders),
        // and a later one must not read a freed texture or a stale count (burst frames, docs/50 C1)
        if (folded > 0) set_folded(0);
        if (multi) multi->release();
        multi.reset();
        vk::destroy_image(o.ctx, extra);
    }
    // The hook of the module sequence must know whether the cells are already in the scene image
    void set_folded(int n) {
        folded = n;
        const float v = n > 0 ? 1.0f : 0.0f;
        pass.set_module_inputs("sequence", "folded", &v, 1);
    }
    FilmPass& pass;
    Offscreen o;
    std::unique_ptr<FilmExtras> extras;  // light sources, halation, Mackie lines, adjacency effects
    std::unique_ptr<MultiExposure> multi;
    vk::Image extra;  // input of the further exposures
    VkDescriptorSet set_extra = VK_NULL_HANDLE;
    VkDescriptorSet set_fold = VK_NULL_HANDLE;  // target of multi as the scene image (folded burst)
    int folded = 0;                             // frames in the folded scene image, 0 = none (multi holds a sum)
    FoldParams fold{};                          // values of the fold
    VkDescriptorSet set0 = VK_NULL_HANDLE;
    uint32_t w = 0, h = 0;
    uint32_t tile_h = 0, stride = 0;  // height of the target (strip with margin) and rows per strip without margin
    uint32_t tile_w = 0;              // width of the target (whole image; for a region, the region with margin)
    uint32_t rw = 0, rh = 0;          // region without margin (0: no region)
    int margin = 0, tile_rows = 0;
    float um = 0.0f;  // µm per pixel of the additional passes
    bool released = false;  // release_gpu_inputs: only the readback buffer is left
    std::array<VkBool32, kModuleHookCount> spec_on{};  // set_specialize: module set of the pipeline
    bool spec_valid = false;
};

OffscreenRenderer::OffscreenRenderer(const vk::Context& ctx, FilmPass& pass) : ctx_(ctx), pass_(pass) {}
OffscreenRenderer::~OffscreenRenderer() {
    // Hung GPU: vkDeviceWaitIdle could block forever, and the GPU may still use the objects of the state: leak them
    if (ctx_.hung) {
        (void)st_.release();
        return;
    }
    if (st_) {
        // vkDeviceWaitIdle requires only the queues of this device to be externally synchronized: the lock applies per
        // device (vk::queue_mutex). In the development (own device) it therefore no longer holds up the viewfinder.
        std::lock_guard<std::mutex> q(vk::queue_mutex(ctx_.device));
        vkDeviceWaitIdle(ctx_.device);
    }
}

bool OffscreenRenderer::setup(uint32_t w, uint32_t h, std::string& error) {
    st_.reset();
    auto state = std::make_unique<State>(ctx_, pass_);
    State& st = *state;
    Offscreen& o = st.o;
    const vk::Context& ctx = ctx_;
    FilmPass& pass = pass_;
    VkDescriptorSet& set0 = st.set0;
    // Input as fp16 (12 M3: half the memory; relative resolution 1·10⁻³, far below the parity thresholds)
    if (!vk::create_image(ctx, vk::ImageKind::Tex2D, VK_FORMAT_R16G16B16A16_SFLOAT, w, h, 1,
                          VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT, o.input, error)) return false;
    // Strips (12 M3): margin from adjacency effects and Mackie lines, target only at strip height
    st.extras = std::make_unique<FilmExtras>(ctx, pass);
    // Pixel size of the settings (format and crop of the photo, docs/49 DEV-01) like the grain; without it 36 mm on the
    // long side of the input
    const float um = pass.last_settings().um_per_px > 0.0f ? pass.last_settings().um_per_px
                                                            : 36000.0f / float(std::max(w, h));
    st.margin = st.extras->tile_margin(um);
    st.tile_rows = tile_rows_;
    st.tile_w = w;
    if (region_w_ > 0 && region_h_ > 0) {  // region: target at region size with margin, at most the whole image
        st.rw = std::min(w, uint32_t(region_w_));
        st.rh = std::min(h, uint32_t(region_h_));
        st.tile_w = std::min(w, st.rw + 2u * uint32_t(st.margin));
        st.tile_h = std::min(h, st.rh + 2u * uint32_t(st.margin));
        st.stride = h;
    } else if (tile_rows_ > 0 && uint32_t(tile_rows_ + 2 * st.margin) < h) {
        st.tile_h = uint32_t(tile_rows_ + 2 * st.margin);
        st.stride = uint32_t(tile_rows_);
    } else {
        st.tile_h = h;
        st.stride = h;
    }
    const uint32_t th = st.tile_h, tw = st.tile_w;
    tiles_ = int((h + st.stride - 1) / st.stride);
    if (!vk::create_image(ctx, vk::ImageKind::Tex2D, VK_FORMAT_R16G16B16A16_SFLOAT, tw, th, 1,
                          VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT, o.target, error)) return false;
    // Readback of a region at once; of the whole image only at the first draw, after the upload (docs/49 DEV-04: 8 B/px
    // less at the peak of the upload)
    if (st.rw > 0 && !vk::create_host_buffer(ctx, VkDeviceSize(st.rw) * st.rh * 8, VK_BUFFER_USAGE_TRANSFER_DST_BIT,
                                             o.readback, error, /*readback=*/true))
        return false;

    VkSamplerCreateInfo sci{VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO};
    // Linear as in the viewfinder: at the pixel centers the same, shifted samples (lateral CA, register offset,
    // color fringing) lie between the pixels instead of on the nearest one
    sci.magFilter = sci.minFilter = VK_FILTER_LINEAR;
    sci.addressModeU = sci.addressModeV = sci.addressModeW = VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
    if (vkCreateSampler(ctx.device, &sci, nullptr, &o.sampler) != VK_SUCCESS) return error = "sampler", false;
    VkDescriptorSetLayoutBinding b0{0, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK_SHADER_STAGE_FRAGMENT_BIT, nullptr};
    VkDescriptorSetLayoutCreateInfo dslci{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO};
    dslci.bindingCount = 1;
    dslci.pBindings = &b0;
    if (vkCreateDescriptorSetLayout(ctx.device, &dslci, nullptr, &o.set0_layout) != VK_SUCCESS)
        return error = "descriptor set layout 0", false;
    VkDescriptorPoolSize ps{VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 3};
    VkDescriptorPoolCreateInfo dpci{VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO};
    dpci.maxSets = 3;  // input, further exposures, folded burst
    dpci.poolSizeCount = 1;
    dpci.pPoolSizes = &ps;
    if (vkCreateDescriptorPool(ctx.device, &dpci, nullptr, &o.pool) != VK_SUCCESS)
        return error = "descriptor pool", false;
    if (!o.scene_set(o.input.view, set0)) return error = "descriptor set 0", false;

    VkAttachmentDescription att{};
    att.format = VK_FORMAT_R16G16B16A16_SFLOAT;
    att.samples = VK_SAMPLE_COUNT_1_BIT;
    att.loadOp = VK_ATTACHMENT_LOAD_OP_DONT_CARE;
    att.storeOp = VK_ATTACHMENT_STORE_OP_STORE;
    att.stencilLoadOp = VK_ATTACHMENT_LOAD_OP_DONT_CARE;
    att.stencilStoreOp = VK_ATTACHMENT_STORE_OP_DONT_CARE;
    att.initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;
    att.finalLayout = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
    VkAttachmentReference ref{0, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL};
    VkSubpassDescription sub{};
    sub.pipelineBindPoint = VK_PIPELINE_BIND_POINT_GRAPHICS;
    sub.colorAttachmentCount = 1;
    sub.pColorAttachments = &ref;
    // Dependencies (tile GPUs, Pixel): write additional passes first, this one reads; afterwards the copy reads
    // into the readback buffer what this one wrote
    VkSubpassDependency deps[2]{};
    deps[0] = {VK_SUBPASS_EXTERNAL, 0,
               VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT,
               VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT | VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,
               VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK_ACCESS_TRANSFER_READ_BIT,
               VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT, 0};
    deps[1] = {0, VK_SUBPASS_EXTERNAL, VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
               VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT, VK_ACCESS_TRANSFER_READ_BIT, 0};
    VkRenderPassCreateInfo rpci{VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO};
    rpci.attachmentCount = 1;
    rpci.pAttachments = &att;
    rpci.subpassCount = 1;
    rpci.pSubpasses = &sub;
    rpci.dependencyCount = 2;
    rpci.pDependencies = deps;
    if (vkCreateRenderPass(ctx.device, &rpci, nullptr, &o.render_pass) != VK_SUCCESS) return error = "render pass", false;
    if (!make_framebuffer(ctx, o.render_pass, o.target.view, tw, th, o.framebuffer)) return error = "framebuffer", false;

    if (!make_module(ctx, shader_viewfinder_vert, shader_viewfinder_vert_size, o.vert, error)) return false;
    VkDescriptorSetLayout layouts[2] = {o.set0_layout, pass.set_layout()};
    VkPushConstantRange pcr{VK_SHADER_STAGE_VERTEX_BIT, 0, 32};
    VkPipelineLayoutCreateInfo plci{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};
    plci.setLayoutCount = 2;
    plci.pSetLayouts = layouts;
    plci.pushConstantRangeCount = 1;
    plci.pPushConstantRanges = &pcr;
    if (vkCreatePipelineLayout(ctx.device, &plci, nullptr, &o.layout) != VK_SUCCESS) return error = "pipeline layout", false;

    // Full-screen triangle without blending; viewport and scissor are set by begin_pass when drawing (whole target)
    if (!make_fullscreen_pipeline(ctx, o.vert, pass.fragment_shader(), o.render_pass, o.layout, o.pipeline, error,
                                  Blend::None))
        return false;

    // Halation as in the lab: pixel size of the output image on the film (135: long side = 36 mm)
    if (!st.extras->prepare_global(w, h, um, error) || !st.extras->prepare_tile(tw, th, um, error)) return false;
    st.um = um;
    st.w = w;
    st.h = h;
    st_ = std::move(state);
    return true;
}

static bool upload_xyz(const vk::Context& ctx, vk::Image& im, const std::vector<float>& xyz, size_t n, std::string& error) {
    vk::JobLabel label("Upload");  // Diagnostics (docs/38 §13): one copy job for the whole image
    return vk::upload_image_fill(ctx, im, n * 4 * sizeof(uint16_t), [&](void* dst) {
        auto* px = static_cast<uint16_t*>(dst);
        // Distribute over all cores (uploading and encoding large images, 12 M3): in small blocks over the fixed
        // threads of the development (util/parallel.h). An even split would wait for the slowest core.
        develop::parallel_elements(
            n, 1 << 15, [&](size_t a, size_t b) { xyz_to_half_rgba(xyz.data() + a * 3, px + a * 4, b - a); }, 65536);
    }, error);
}

// Values of the module sequence for the fold of a burst; false: the module is off, further exposures go into the sum H
static bool fold_params(const FilmPass& pass, FoldParams& out) {
    const float* v = pass.module_uniforms(kModule_sequence);
    std::copy(v + 1, v + 4, out.begin() + 1);  // kind, slit, reverse (0: number of the frame, record_fold)
    std::copy(v + 4, v + 7, out.begin() + 4);  // upright axes of the crop
    std::copy(v + 8, v + 11, out.begin() + 8);
    return v[0] > 0.5f;
}

bool OffscreenRenderer::exposures_stale() const {
    if (!st_ || !st_->multi || (st_->folded == 0 && st_->multi->count() == 0)) return false;
    FoldParams now = st_->fold;  // the numbers of frames stay
    const bool on = fold_params(pass_, now);
    return on != (st_->folded > 0) || (on && now != st_->fold);
}

bool OffscreenRenderer::add_exposure(const std::vector<float>& xyz, int width, int height, std::string& error, int total) {
    if (!st_ || st_->released || st_->w != uint32_t(width) || st_->h != uint32_t(height))
        return error = "further exposure: size differs from the image", false;
    State& st = *st_;
    if (!st.multi) {
        st.multi = std::make_unique<MultiExposure>(ctx_, pass_);
        if (!st.multi->prepare(st.w, st.h, error)) return false;
        if (!vk::create_image(ctx_, vk::ImageKind::Tex2D, VK_FORMAT_R16G16B16A16_SFLOAT, st.w, st.h, 1,
                              VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT, st.extra, error)) return false;
        if (!st.o.scene_set(st.extra.view, st.set_extra) || !st.o.scene_set(st.multi->view(), st.set_fold))
            return error = "descriptor set", false;
    }
    if (!upload_xyz(ctx_, st.extra, xyz, size_t(st.w) * st.h, error)) return false;
    pass_.update(pass_.last_settings());
    vk::OneShot shot(ctx_);
    VkCommandBuffer cmd = shot.begin(error);
    if (!cmd) return false;
    const float identity[8] = {1, 0, 0, 0, 0, 1, 0, 0};
    FoldParams fold{};
    if (st.multi->count() == 0 && fold_params(pass_, fold)) {  // burst folded by position (docs/50 #41 to #45)
        const int k = std::max(st.folded, 1);
        fold[7] = float(std::max(total, k + 1));
        auto record = [&](int frame, VkDescriptorSet set) {
            fold[0] = float(frame);
            return st.multi->record_fold(cmd, st.o.set0_layout, set, st.set0, fold, error);
        };
        if ((st.folded == 0 && !record(0, st.set0)) || !record(k, st.set_extra)) return false;
        if (!shot.submit_and_wait(error)) return false;
        st.fold = fold;
        st.set_folded(k + 1);
        return true;
    }
    float weights[4];
    burst_frame_weights(pass_, st.multi->count(), weights);  // multiple exposure or burst frame (docs/50 C1)
    if (!st.multi->record_add(cmd, st.o.set0_layout, st.set_extra, identity, error, weights)) return false;
    if (!shot.submit_and_wait(error)) return false;
    st.multi->bind();
    return true;
}

void OffscreenRenderer::clear_exposures() {
    if (!st_ || !st_->multi) return;
    st_->multi->clear();
    st_->set_folded(0);
}

bool OffscreenRenderer::set_input(const std::vector<float>& xyz, int width, int height, std::string& error) {
    const uint32_t w = static_cast<uint32_t>(width), h = static_cast<uint32_t>(height);
    if (!st_ || st_->released || st_->w != w || st_->h != h || st_->tile_rows != tile_rows_ ||
        (region_w_ > 0) != (st_->rw > 0) || (region_w_ > 0 && (st_->rw != std::min(w, uint32_t(region_w_)) ||
                                                                 st_->rh != std::min(h, uint32_t(region_h_))))) {
        const auto t0 = std::chrono::steady_clock::now();
        if (!setup(w, h, error)) return false;
        setup_ms_ = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
    } else {
        setup_ms_ = 0.0;
        if (st_->folded > 0) clear_exposures();  // the fold contains the old input
    }
    return upload_xyz(ctx_, st_->o.input, xyz, size_t(w) * h, error);
}

float half_to_srgb255(uint16_t h) {
    static const std::vector<float> lut = [] {
        std::vector<float> t(65536);
        for (uint32_t i = 0; i < 65536; ++i) {
            const float v = half_to_float(static_cast<uint16_t>(i));
            const double x = std::isnan(v) ? 0.0 : std::clamp(double(v), 0.0, 1.0);
            const double e = develop::encode_srgb(x);
            t[i] = float(e * 255.0);
        }
        return t;
    }();
    return lut[h];
}

void pixel_srgb255(const uint16_t* px, float out[3]) {
    // Non-negative halves up to 1.0 (0x3C00) are ordered like their bits: fast path through the table
    if (px[0] <= 0x3C00 && px[1] <= 0x3C00 && px[2] <= 0x3C00) {
        for (int c = 0; c < 3; ++c) out[c] = half_to_srgb255(px[c]);
        return;
    }
    const float lin[3] = {half_to_float(px[0]), half_to_float(px[1]), half_to_float(px[2])};
    float o[3];
    develop::to_output_space(lin, o, develop::OutputSpace::Srgb);
    for (int c = 0; c < 3; ++c) out[c] = float(develop::encode_srgb(o[c]) * 255.0);
}

namespace {

// Readback buffer RGBA fp16 (n pixels) → linear RGB in float, alpha is dropped
void read_linear(const uint16_t* px, size_t n, std::vector<float>& out) {
    out.resize(n * 3);
    for (size_t i = 0; i < n; ++i)
        for (int c = 0; c < 3; ++c) out[i * 3 + c] = half_to_float(px[i * 4 + c]);
}

}  // namespace

bool OffscreenRenderer::render(std::vector<float>& out, std::string& error) {
    if (!draw(error)) return false;
    const uint32_t w = st_->w, h = st_->h;
    read_linear(static_cast<const uint16_t*>(st_->o.readback.mapped), size_t(w) * h, out);
    return true;
}

bool OffscreenRenderer::render_rgba8(std::vector<uint8_t>& rgba, std::vector<float>* linear, std::string& error) {
    return draw(error) && encode_rgba8(rgba, linear);
}

bool OffscreenRenderer::render_rgba8(uint8_t* dst, size_t capacity, std::string& error) {
    if (capacity < rgba8_size()) return error = "buffer too small", false;
    if (!draw(error)) return false;
    encode_into(dst);
    return true;
}

size_t OffscreenRenderer::rgba8_size() const { return st_ ? size_t(st_->w) * st_->h * 4 : 0; }

bool OffscreenRenderer::encode_rgba8(std::vector<uint8_t>& rgba, std::vector<float>* linear) const {
    if (!st_) return false;
    rgba.resize(rgba8_size());
    encode_into(rgba.data());
    if (linear) read_linear(static_cast<const uint16_t*>(st_->o.readback.mapped), size_t(st_->w) * st_->h, *linear);
    return true;
}

void OffscreenRenderer::encode_into(uint8_t* rgba) const {
    const uint16_t* px = static_cast<const uint16_t*>(st_->o.readback.mapped);
    half_to_srgb255(0);  // create the table once before the threads read
    const int w = int(st_->w), h = int(st_->h);
    develop::parallel_rows(h, [&](int y0, int y1) {
        std::vector<float> lat0, lat1;  // grid rows of the coarse noise, per thread
        for (int y = y0; y < y1; ++y) {
            // Coarse noise once per pixel, the same for all channels; dither per pixel coordinate, hence
            // independent of the split across the threads (see dither.h)
            const DitherRow row(y, w, lat0, lat1);
            size_t i = size_t(y) * size_t(w);
            for (int x = 0; x < w; ++x, ++i) {
                const float g = row.coarse(x);
                float e[3];
                pixel_srgb255(&px[i * 4], e);
                for (int c = 0; c < 3; ++c) rgba[i * 4 + c] = quantize8_dither(e[c], g, x, y, c);
                rgba[i * 4 + 3] = 255;
            }
        }
    }, 16);
}

bool OffscreenRenderer::render_half(const uint16_t*& data, std::string& error) {
    if (!draw(error)) return false;
    data = static_cast<const uint16_t*>(st_->o.readback.mapped);
    return true;
}

void OffscreenRenderer::release_gpu_inputs() {
    if (!st_ || st_->released || ctx_.hung) return;
    State& st = *st_;
    // Every draw waited for its jobs (submit_and_wait): nothing on the GPU uses these objects any more
    if (st.multi) st.multi->release();  // unbind from the film pass before the target goes
    st.multi.reset();
    st.set_folded(0);
    st.extras.reset();
    vk::destroy_image(ctx_, st.extra);
    if (st.o.framebuffer) vkDestroyFramebuffer(ctx_.device, st.o.framebuffer, nullptr);
    st.o.framebuffer = VK_NULL_HANDLE;
    vk::destroy_image(ctx_, st.o.target);
    vk::destroy_image(ctx_, st.o.input);
    st.released = true;
}

int OffscreenRenderer::tile_height() const { return st_ ? int(st_->tile_h) : 0; }
int OffscreenRenderer::tile_margin() const { return st_ ? st_->margin : 0; }

// set_specialize: the prepasses switch modules on by binding their textures, so the set is known only here. No job of
// this renderer is running (each one is waited for), so the old pipeline can go.
bool OffscreenRenderer::specialize(std::string& error) {
    if (!specialize_) return true;
    State& st = *st_;
    pass_.update(pass_.last_settings());
    if (st.spec_valid && pass_.modules_on() == st.spec_on) return true;
    const ModuleSpecialization spec(pass_.modules_on());
    VkPipeline p = VK_NULL_HANDLE;
    if (!make_fullscreen_pipeline(ctx_, st.o.vert, pass_.fragment_shader(), st.o.render_pass, st.o.layout, p, error,
                                  Blend::None, 1, &spec.info))
        return false;
    vkDestroyPipeline(ctx_.device, st.o.pipeline, nullptr);
    st.o.pipeline = p;
    st.spec_on = pass_.modules_on();
    st.spec_valid = true;
    return true;
}

bool OffscreenRenderer::draw(std::string& error) {
    if (!st_ || st_->released) return error = "no input image", false;
    if (st_->rw > 0) return error = "Region: use render_region", false;
    State& st = *st_;
    Offscreen& o = st.o;
    const vk::Context& ctx = ctx_;
    if (!o.readback.buffer && !vk::create_host_buffer(ctx, VkDeviceSize(st.w) * st.h * 8, VK_BUFFER_USAGE_TRANSFER_DST_BIT,
                                                      o.readback, error, /*readback=*/true))
        return false;
    FilmPass& pass = pass_;
    const uint32_t w = st.w, h = st.h, th = st.tile_h;
    // Folded burst as the scene; switched off since then: the main frame
    const VkDescriptorSet set0 = st.folded > 0 && pass.modules_on()[kModule_sequence] ? st.set_fold : st.set0;
    const FilmSettings settings = pass.last_settings();
    const float identity[8] = {1, 0, 0, 0, 0, 1, 0, 0};  // uv = st
    const bool tiled = th < h;
    // Controls may have changed since creation (bloom, adjacency effects on or off; set_input often runs before
    // update): prepare the prepasses again, otherwise no effect. With the same size prepare creates nothing new, it
    // only binds; the margin comes from setup and is an upper bound for all controls (Prepass::tile_margin_px).
    pass.update(settings);
    if (!st.extras->prepare_global(w, h, st.um, error) || !st.extras->prepare_tile(st.tile_w, th, st.um, error))
        return false;
    if (!specialize(error)) return false;
    pass.set_pixel_uv(true);
    struct ResetPixelUv {  // also on abort: the viewfinder computes with the interpolated uv again
        FilmPass& p;
        ~ResetPixelUv() { p.set_pixel_uv(false); p.set_tile_origin(0.0f, 0.0f); }  // also the origin after a failed strip (FILM-07)
    } reset_pixel_uv{pass};
    vk::OneShot shot(ctx);  // one command buffer for all jobs; begin() resets it each time
    // Viewfinder images at the last job: wait only if none has been displayed since (docs/38 §13)
    uint64_t seen = activity::viewfinder_presents();
    if (tiled) {  // light sources and halation once for the whole image
        vk::JobLabel label("Light sources/Halation");  // Diagnostics (docs/38 §13)
        pass.set_tile_origin(0.0f, 0.0f);
        pass.update(settings);
        VkCommandBuffer cmd = shot.begin(error);
        if (!cmd) return false;
        activity::yield_to_viewfinder(kYieldNs, seen);
        // Viewfinder running (docs/38 §13): light sources and halation of the whole image were one job of 0.2–0.25 s;
        // the viewfinder stood still that long. Tiling would not work without changing the image (reach of the light
        // sources), so the job is submitted after every render pass, with priority for the viewfinder in between (end_pass).
        struct Split {
            vk::OneShot& shot;
            VkCommandBuffer cmd;
            uint64_t& seen;
            std::string error;
        } sp{shot, cmd, seen, {}};
        PassSplit split;
        split.user = &sp;
        split.split = [](void* user) {
            auto& s = *static_cast<Split*>(user);
            if (!s.shot.submit_and_wait(s.error)) return false;
            activity::yield_to_viewfinder(kYieldNs, s.seen);
            return s.shot.begin(s.error) == s.cmd;  // OneShot resets the same command buffer
        };
        {
            ScopedPassSplit scope(&split);  // always: the viewfinder may start during the photo
            if (!st.extras->record_global(cmd, o.set0_layout, set0, identity, error)) return false;
        }
        if (split.failed) return error = sp.error.empty() ? "partial job" : sp.error, false;
        if (!shot.submit_and_wait(error)) return false;
    }
    vk::JobLabel label("Strips");  // Diagnostics (docs/38 §13)
    stripe_ms_.clear();
    for (uint32_t y0 = 0; y0 < h; y0 += st.stride) {
        const uint32_t y1 = std::min(h, y0 + st.stride);
        // Region with margin, anchored at the image edge (there the image edge applies as in the whole image)
        const uint32_t ya = tiled ? uint32_t(std::clamp(int(y0) - st.margin, 0, int(h - th))) : 0u;
        pass.set_tile_origin(0.0f, float(ya));
        pass.update(settings);
        const float push[8] = {1, 0, 0, 0, 0, float(th) / float(h), float(ya) / float(h), 0};  // v = (ya + t·th) / h
        VkCommandBuffer cmd = shot.begin(error);
        if (!cmd) return false;
        if (tiled ? !st.extras->record_tile(cmd, o.set0_layout, set0, push, error)
                  : !st.extras->record(cmd, o.set0_layout, set0, identity, error))
            return false;
        begin_pass(cmd, o.render_pass, o.framebuffer, w, th);
        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, o.pipeline);
        VkDescriptorSet sets[2] = {set0, pass.set()};
        vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, o.layout, 0, 2, sets, 0, nullptr);
        vkCmdPushConstants(cmd, o.layout, VK_SHADER_STAGE_VERTEX_BIT, 0, sizeof push, push);
        vkCmdDraw(cmd, 3, 1, 0, 0);
        vkCmdEndRenderPass(cmd);
        VkBufferImageCopy region{};
        region.bufferOffset = VkDeviceSize(y0) * w * 8;
        region.imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
        region.imageOffset = {0, int32_t(y0 - ya), 0};
        region.imageExtent = {w, y1 - y0, 1};
        vkCmdCopyImageToBuffer(cmd, o.target.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, o.readback.buffer, 1, &region);
        VkBufferMemoryBarrier host{VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER};  // make the copy visible to the host
        host.srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
        host.dstAccessMask = VK_ACCESS_HOST_READ_BIT;
        host.srcQueueFamilyIndex = host.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        host.buffer = o.readback.buffer;
        host.offset = region.bufferOffset;
        host.size = VkDeviceSize(y1 - y0) * w * 8;
        vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_HOST_BIT, 0, 0, nullptr, 1, &host, 0,
                             nullptr);
        // Viewfinder running (docs/38 §13): at most one strip per viewfinder image; if it already had its slot since the
        // last one, the strip goes immediately, otherwise wait briefly for its next image
        activity::yield_to_viewfinder(kYieldNs, seen);
        if (!shot.submit_and_wait(error)) return false;
        // GPU time of the strip from the timestamps; without timestamps the wait for the fence instead
        stripe_ms_.push_back(vk::last_job_gpu_ms() > 0.0 ? vk::last_job_gpu_ms() : vk::last_job_ms());
    }
    pass.set_tile_origin(0.0f, 0.0f);
    vk::invalidate_for_host(ctx, o.readback);
    return true;
}

bool OffscreenRenderer::render_region_rgba8(int x, int y, std::vector<uint8_t>& rgba, int& ox, int& oy,
                                            std::string& error) {
    if (!st_ || st_->rw == 0) return error = "no region created", false;
    rgba.resize(size_t(st_->rw) * st_->rh * 4);
    return render_region_rgba8(x, y, rgba.data(), rgba.size(), ox, oy, error);
}

bool OffscreenRenderer::render_region_rgba8(int x, int y, uint8_t* rgba, size_t capacity, int& ox, int& oy,
                                            std::string& error) {
    if (!st_ || st_->rw == 0) return error = "no region created", false;
    if (capacity < size_t(st_->rw) * st_->rh * 4) return error = "buffer too small", false;
    State& st = *st_;
    Offscreen& o = st.o;
    const vk::Context& ctx = ctx_;
    FilmPass& pass = pass_;
    const uint32_t w = st.w, h = st.h, tw = st.tile_w, th = st.tile_h, rw = st.rw, rh = st.rh;
    ox = std::clamp(x, 0, int(w - rw));
    oy = std::clamp(y, 0, int(h - rh));
    // Target with margin around the region, anchored at the image edge (there the image edge applies as in the whole image)
    const uint32_t xa = uint32_t(std::clamp(ox - st.margin, 0, int(w - tw)));
    const uint32_t ya = uint32_t(std::clamp(oy - st.margin, 0, int(h - th)));
    const FilmSettings settings = pass.last_settings();
    const float identity[8] = {1, 0, 0, 0, 0, 1, 0, 0};
    pass.update(settings);
    if (!st.extras->prepare_global(w, h, st.um, error) || !st.extras->prepare_tile(tw, th, st.um, error))
        return false;  // controls changed since creation (see draw)
    if (!specialize(error)) return false;
    pass.set_pixel_uv(true);
    struct ResetPixelUv {
        FilmPass& p;
        ~ResetPixelUv() { p.set_pixel_uv(false); p.set_tile_origin(0.0f, 0.0f); }
    } reset_pixel_uv{pass};
    vk::OneShot shot(ctx);  // one command buffer for both jobs; begin() resets it each time
    {  // light sources, light leak and halation for the whole image
        pass.set_tile_origin(0.0f, 0.0f);
        pass.update(settings);
        VkCommandBuffer cmd = shot.begin(error);
        if (!cmd) return false;
        if (!st.extras->record_global(cmd, o.set0_layout, st.set0, identity, error) || !shot.submit_and_wait(error))
            return false;
    }
    pass.set_tile_origin(float(xa), float(ya));
    pass.update(settings);
    // u = (xa + s·tw) / w, v = (ya + t·th) / h
    const float push[8] = {float(tw) / float(w), 0, float(xa) / float(w), 0, 0, float(th) / float(h), float(ya) / float(h), 0};
    VkCommandBuffer cmd = shot.begin(error);
    if (!cmd) return false;
    if (!st.extras->record_tile(cmd, o.set0_layout, st.set0, push, error)) return false;
    begin_pass(cmd, o.render_pass, o.framebuffer, tw, th);
    vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, o.pipeline);
    VkDescriptorSet sets[2] = {st.set0, pass.set()};
    vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, o.layout, 0, 2, sets, 0, nullptr);
    vkCmdPushConstants(cmd, o.layout, VK_SHADER_STAGE_VERTEX_BIT, 0, sizeof push, push);
    vkCmdDraw(cmd, 3, 1, 0, 0);
    vkCmdEndRenderPass(cmd);
    VkBufferImageCopy region{};
    region.imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
    region.imageOffset = {int32_t(uint32_t(ox) - xa), int32_t(uint32_t(oy) - ya), 0};
    region.imageExtent = {rw, rh, 1};
    vkCmdCopyImageToBuffer(cmd, o.target.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, o.readback.buffer, 1, &region);
    VkBufferMemoryBarrier host{VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER};
    host.srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
    host.dstAccessMask = VK_ACCESS_HOST_READ_BIT;
    host.srcQueueFamilyIndex = host.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    host.buffer = o.readback.buffer;
    host.size = VkDeviceSize(rw) * rh * 8;
    vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_HOST_BIT, 0, 0, nullptr, 1, &host, 0,
                         nullptr);
    if (!shot.submit_and_wait(error)) return false;
    vk::invalidate_for_host(ctx, o.readback);
    // Encode like encode_rgba8, dither from the position in the whole image (same result as there)
    const uint16_t* px = static_cast<const uint16_t*>(o.readback.mapped);
    half_to_srgb255(0);
    const int x0 = ox, y0 = oy;
    develop::parallel_rows(int(rh), [&](int r0, int r1) {
        std::vector<float> lat0, lat1;
        for (int r = r0; r < r1; ++r) {
            const DitherRow row(y0 + r, x0 + int(rw), lat0, lat1);
            size_t i = size_t(r) * rw;
            for (int c0 = 0; c0 < int(rw); ++c0, ++i) {
                const int gx = x0 + c0;
                const float g = row.coarse(gx);
                float e[3];
                pixel_srgb255(&px[i * 4], e);
                for (int c = 0; c < 3; ++c) rgba[i * 4 + c] = quantize8_dither(e[c], g, gx, y0 + r, c);
                rgba[i * 4 + 3] = 255;
            }
        }
    }, 16);
    return true;
}

}  // namespace nlg::preview
