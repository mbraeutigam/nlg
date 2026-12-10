// JPEG XL (libjxl) for the output (docs/09 §3.1): 16 bit RGB (docs/49 DEV-11), lossy, in a container. The color space
// is stored as color encoding in the image (sRGB or Display P3, both with sRGB tone curve), an ICC profile is not
// needed.
// The app attaches EXIF and XMP as separate boxes.
#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace nlg::develop {

struct JxlOptions {
    int quality = 95;          // like JPEG (0 … 100), via JxlEncoderDistanceFromQuality
    bool display_p3 = false;
    int effort = 5;            // 1 … 9; 5 keeps the encoding time on the phone at about one second per 12 MP
};

bool encode_jxl(const uint16_t* rgb, int w, int h, const JxlOptions& opt, std::vector<uint8_t>& out, std::string& error);

}  // namespace nlg::develop
