// DNG opcodes of the raw stage (docs/04 §3): FixBadPixels (list 1), GainMap (lists 2/3), WarpRectilinear (list 3).
// Mirror image of lab/nlglab/sources/dng_opcodes.py; the rules are stated there.
#pragma once

#include <cstdint>
#include <string>
#include <unordered_map>
#include <vector>

namespace nlg::develop {

struct Opcode {
    uint32_t id = 0, flags = 0;
    std::vector<uint8_t> params;
};

// Reads an opcode list (big endian). Empty data = empty list.
bool parse_opcodes(const std::vector<uint8_t>& data, std::vector<Opcode>& out, std::string& error);

// List 1: replacement values for defective pixels of the stored raw image (index y·w + x → raw value).
// img: width · height values.
void bad_pixel_values(const uint16_t* img, int width, int height, const std::vector<Opcode>& ops,
                      std::unordered_map<size_t, double>& replace);
inline void bad_pixel_values(const std::vector<uint16_t>& img, int width, int height, const std::vector<Opcode>& ops,
                             std::unordered_map<size_t, double>& replace) {
    bad_pixel_values(img.data(), width, height, ops, replace);
}

// List 2: GainMaps per color on the demosaiced image (H × W × 3, in place). pattern as in RawImage.
void apply_gain_maps_cfa(std::vector<float>& rgb, int width, int height, const int pattern[2][2],
                         const std::vector<Opcode>& ops);

// List 3: GainMap per plane, WarpRectilinear (in place; warp needs one plane of intermediate storage).
void apply_list3(std::vector<float>& rgb, int width, int height, const std::vector<Opcode>& ops);

}  // namespace nlg::develop
