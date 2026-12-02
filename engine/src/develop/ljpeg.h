// Lossless JPEG (ITU T.81, process 14, "LJ92") for compressed DNGs (compression 7).
// Mirror image of lab/nlglab/sources/ljpeg.py; the rules are stated there.
#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

namespace nlg::develop {

// Decodes a JPEG block. out: rows × (cols · components) values, components interleaved per row.
// max_samples > 0: at most this many values (tile in the DNG); a larger frame is rejected at the SOF3.
bool decode_ljpeg(const uint8_t* data, size_t size, std::vector<uint16_t>& out, int& rows, int& samples_per_row,
                  std::string& error, uint64_t max_samples = 0);

}  // namespace nlg::develop
