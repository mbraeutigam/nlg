// Output of the development (docs/09 §3, §5): crop to the film format, rotated upright, fixed size in linear
// light (Lanczos 3), target color space (sRGB, Display P3) with hue-preserving gamut mapping, JPEG 8 bit or TIFF 16 bit
// with embedded ICC profile.
#pragma once

#include <cmath>
#include <cstdint>
#include <string>
#include <vector>

#include "develop/icc.h"

namespace nlg::develop {

// RgbaFile: RGBA 8 bit like Rgba8, but upright and cropped as a file result (the app encodes WebP, docs/09 §3.1)
enum class OutputFormat { Rgba8 = 0, Jpeg = 1, Tiff16 = 2, Jxl = 3, RgbaFile = 4 };

struct OutputOptions {
    OutputFormat format = OutputFormat::Rgba8;
    OutputSpace space = OutputSpace::Srgb;
    double aspect = 0.0;          // long : short side; 0 = whole image
    double zoom = 1.0;            // crop after the format, centered (docs/14 §4.4); 1 = none
    double format_long_mm = 36.0; // long side of the film format (grain scale)
    double megapixels = 0.0;      // 0 = full size
    int frame_long = 0, frame_short = 0;  // reference frame (e.g. 4080 × 3072); if set: takes precedence over megapixels
    int quality = 95;
    bool subsampling420 = false;
    std::vector<uint8_t> exif;    // APP1 content for JPEG
};

struct Rect {
    int x = 0, y = 0, w = 0, h = 0;
};

// Crop in upright coordinates (width × height after rotation), centered.
Rect aspect_crop(int upright_w, int upright_h, double aspect);

// Crop of the output: format, then zoom (region 1/zoom per side, centered).
Rect output_crop(int upright_w, int upright_h, double aspect, double zoom);

// Output size with exactly megapixels (0 = unchanged), aspect ratio preserved; also enlarges.
// With a reference frame (frame_long × frame_short, e.g. 4080 × 3072): the format is cut from the frame like on
// a phone camera (4:3 → 4080 × 3072, 1:1 → 3072 × 3072, 16:9 → 4080 × 2295), the same at every zoom (docs/21).
// aspect > 0: aspect ratio of the format instead of the (rounded) region; if it lies within 1% of the frame
// (4:3 at 4080 × 3072), the frame applies exactly.
void output_size(int w, int h, double megapixels, int& ow, int& oh, int frame_long = 0, int frame_short = 0,
                 double aspect = 0.0);

// sRGB tone curve (also applies to Display P3)
inline double encode_srgb(double x) {
    return x <= 0.0031308 ? 12.92 * x : 1.055 * std::pow(x, 1.0 / 2.4) - 0.055;
}

// Linear sRGB (may lie outside 0 … 1) → target space, hue-preserving into 0 … 1.
void to_output_space(const float* in, float* out, OutputSpace space);

// half: readback buffer of the development (RGBA fp16, w × h, before rotation); orientation as EXIF.
// Result: encoded file (JPEG/TIFF) or RGBA 8 bit, upright, cropped, downscaled.
bool encode_output(const uint16_t* half, int w, int h, int orientation, const OutputOptions& opt,
                   std::vector<uint8_t>& out, int& out_w, int& out_h, std::string& error);

// TIFF 16 bit RGB with ICC profile (export).
std::vector<uint8_t> encode_tiff16(const uint16_t* rgb, int width, int height, const std::vector<uint8_t>& icc);
// Header, tags and ICC profile of that file; the samples (width × height × 3, 16 bit little endian) follow directly.
std::vector<uint8_t> tiff16_head(int width, int height, const std::vector<uint8_t>& icc);

}  // namespace nlg::develop
