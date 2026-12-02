// Baseline JPEG (ITU T.81) for the output (docs/09 §3.1): YCbCr 4:4:4 or 4:2:0, quantization like IJG by
// quality, standard Huffman tables, APP1 (EXIF, passed in finished) and APP2 (ICC profile, in chunks).
#pragma once

#include <cstdint>
#include <vector>

namespace nlg::develop {

struct JpegOptions {
    int quality = 95;
    bool subsampling420 = false;
    std::vector<uint8_t> exif;  // content of APP1 without marker (starts with "Exif\0\0"), empty = none
    std::vector<uint8_t> icc;   // ICC profile, empty = none
};

// rgb: width × height × 3, 8 bit, rows from the top.
std::vector<uint8_t> encode_jpeg(const uint8_t* rgb, int width, int height, const JpegOptions& options);

}  // namespace nlg::develop
