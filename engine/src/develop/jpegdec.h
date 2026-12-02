// Baseline JPEG decoder for lossy DNGs (compression 34892, docs/04 §3). Implementation of
// lab/nlglab/sources/jpeg_baseline.py: integer like libjpeg (ISLOW IDCT, "fancy" upsampling, YCbCr tables),
// hence bit-identical with common decoders. Sequential, Huffman, 8 bit, 1–4 components, restart markers.
#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

namespace nlg::develop {

// out: H × W × components, 8 bit. max_width/max_height > 0: expected size (tile in the DNG); a frame that
// extends beyond that by more than up to the next whole MCU is rejected at the SOF before any allocation.
bool decode_jpeg_baseline(const uint8_t* data, size_t size, std::vector<uint8_t>& out, int& width, int& height,
                          int& components, std::string& error, int max_width = 0, int max_height = 0);

}  // namespace nlg::develop
