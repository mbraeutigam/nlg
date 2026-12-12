// Burst merge in Bayer space (docs/04 §3, stage A) and DNG writer for the result.
// Mirror image of lab/nlglab/sources/merge.py; the rules are stated there.
#pragma once

#include <cstddef>
#include <cstdint>
#include <memory>
#include <string>
#include <utility>
#include <vector>

namespace nlg::develop {

struct MergeInfo {
    int width = 0, height = 0, frames = 0;
    double n_eff = 1.0;   // effective number of averaged frames (noise reduction)
    double mean_weight = 0.0;  // mean weight of the remaining frames
};

// HDR merge of an exposure bracket (docs/16 M2; with blend_ref M3: frame ref is then the merged burst, the
// others only count near their white value). Mirror image of lab/nlglab/sources/hdr.py (bracket_merge_dngs).
struct BracketInfo {
    int width = 0, height = 0, frames = 0;
    double n_eff = 1.0;        // noise reduction relative to the reference (ratio of the variances, valid pixels)
    double scale = 1.0;        // factor on the reference scale before writing (≤ 1)
    double baseline_ev = 0.0;  // BaselineExposure = log2(1 / scale)
    double min_ghost = 1.0;    // smallest ghost factor of a tile
};

// Upper limit for merge_bracket_dngs (docs/49 RAW-07): about 14 bytes per raw pixel and frame stay in memory together
// (frame as float, variance per quad, sums). 3 frames at 12.5 MP (≈ 525 MB) fit; 2 or more frames at 50 MP are refused
// with an error, the app then keeps the reference frame.
constexpr size_t kBracketMaxBytes = size_t(1200) << 20;
constexpr bool bracket_fits(size_t frames, size_t pixels) { return frames * pixels * 14 <= kBracketMaxBytes; }

// exposures: exposure per frame (time × gain, arbitrary unit). All frames are in memory simultaneously
// (image as float, variance per quad); see kBracketMaxBytes.
bool merge_bracket_dngs(const std::vector<std::string>& paths, const std::vector<double>& exposures, int ref,
                        const std::string& out_path, bool blend_ref, BracketInfo& info, std::string& error);

// Reads the frames (same camera, same exposure), merges them onto frame ref and writes a DNG with 16 bit
// to out_path. Up to max_in_memory frames and at most kMergeInMemoryBytes (merge_in_memory) all are in
// memory simultaneously (≈ 48 MB per frame at 12 MP); with more (long burst at night, large images)
// every frame is read twice, once for alignment and once for assembly, and only the reference,
// two further frames and the sums are in memory. The result is the same in both cases.
constexpr int kMergeInMemory = 6;
// Upper limit for the images of all frames in memory at once (float, 4 bytes per pixel). 6 frames at 12.5 MP
// (4080 × 3072) ≈ 300 MB fit; at 50 MP 6 frames including sums would be ≈ 2.2 GB peak (low-memory killer), there
// at most 3 frames fit (≈ 600 MB), above that the frame-by-frame path.
constexpr size_t kMergeInMemoryBytes = size_t(600) << 20;
// Decides whether merge_dngs holds all frames simultaneously: at most max_frames frames and together at most
// kMergeInMemoryBytes; otherwise in sequence (one read ahead). The result is the same in both cases.
constexpr bool merge_in_memory(size_t frames, size_t pixels, int max_frames) {
    return frames <= size_t(max_frames) && frames * pixels * sizeof(float) <= kMergeInMemoryBytes;
}
bool merge_dngs(const std::vector<std::string>& paths, int ref, const std::string& out_path, MergeInfo& info,
                std::string& error, int max_in_memory = kMergeInMemory);


// Burst modes (docs/50 C1): shift every frame except ref globally onto frame ref (global_shift of the merge, whole quads,
// so the Bayer phase stays) and rewrite it in place as a 16-bit DNG with its own metadata. A frame without a shift stays
// unchanged. shifts receives the shift per frame in raw pixels (dy, dx; (0, 0) for ref).
bool align_burst_dngs(const std::vector<std::string>& paths, int ref_index, std::vector<std::pair<int, int>>& shifts,
                      std::string& error);

// Long exposure (docs/25): many short frames of the same exposure into one image. Unlike merge_dngs without
// weights, because the motion is intended. Handheld, every frame is aligned globally to the first.
struct StackInfo {
    int width = 0, height = 0, frames = 0;
    double mean_shift = 0.0;  // mean shift in raw pixels (steadiness of the phone)
};

class LongStack {
public:
    LongStack();
    ~LongStack();
    // ref_dng: first frame (metadata and image); trails: carry light trails; align: align handheld
    bool begin(const std::string& ref_dng, bool trails, bool align, std::string& error);
    // Raw image of the camera (16 bit, row stride in pixels): the whole buffer, in the same position as the stored
    // raw image of the first DNG; reading starts from its ActiveArea. Black level per Bayer position (2 × 2), white level
    bool add(const uint16_t* raw, int width, int height, int row_stride, const float black[4], float white,
             std::string& error);
    bool finish(const std::string& out_path, StackInfo& info, std::string& error);
    int frames() const;

private:
    struct State;
    std::unique_ptr<State> s_;
};

}  // namespace nlg::develop
