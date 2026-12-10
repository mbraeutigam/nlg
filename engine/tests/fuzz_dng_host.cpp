// Host fuzz loop for the DNG reader (read_dng_memory): flips random bytes in each test DNG/TIFF with a fixed seed and
// reads the result. A file that the reader accepts goes on through the raw stage (develop_scene at 256 px, docs/49
// RAW-19): hot pixels, demosaic, opcode lists 2 and 3, colour matrices, meter. Crashes, sanitizer reports and hangs
// are findings; read and develop errors are expected. NaN results are counted, not failed.
//
// Build and run on the Mac (from the repo root):
//
//   clang++ -std=c++20 -O1 -g -fsanitize=address,undefined -fno-sanitize-recover=undefined \
//       -DMAP_POPULATE=0 -Iengine/src -Iengine/include \
//       engine/tests/fuzz_dng_host.cpp engine/src/develop/raw.cpp engine/src/develop/opcodes.cpp \
//       engine/src/develop/ljpeg.cpp engine/src/develop/jpegdec.cpp engine/src/develop/denoise.cpp \
//       -o /tmp/fuzz_dng_host
//   /tmp/fuzz_dng_host lab/data/test/pixel_raw.dng [more files …] [--iterations N] [--seed S]
//
// -DMAP_POPULATE=0: macOS has no MAP_POPULATE (denoise.cpp, only needed for denoise_fits). Without file arguments it
// reads lab/data/test/pixel_raw.dng. Default: 2000 iterations per file, seed 1. Not part of the device test build.
//
// Seed with BlackLevelDeltaH/V (RAW-04), made by the lab writer; pass it as a further file:
//
//   lab/.venv/bin/python -c "import numpy as np; from nlglab.sources import raw; \
//       y, x = np.mgrid[0:64, 0:64]; raw.write_dng('/tmp/black_delta.dng', (1000 + y + x).astype(np.uint16), \
//       color_matrix1=np.eye(3), white=4095, black_delta_h=[0.5 * i for i in range(64)], \
//       black_delta_v=[1.0 * i for i in range(64)])"
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <iterator>
#include <random>
#include <string>
#include <vector>

#include "develop/raw.h"

int main(int argc, char** argv) {
    std::vector<std::string> files;
    int iterations = 2000;
    uint32_t seed = 1;
    for (int i = 1; i < argc; ++i) {
        if (!std::strcmp(argv[i], "--iterations") && i + 1 < argc) iterations = std::atoi(argv[++i]);
        else if (!std::strcmp(argv[i], "--seed") && i + 1 < argc) seed = uint32_t(std::strtoul(argv[++i], nullptr, 10));
        else files.push_back(argv[i]);
    }
    if (files.empty()) files.push_back("lab/data/test/pixel_raw.dng");
    for (const std::string& path : files) {
        std::ifstream f(path, std::ios::binary);
        const std::vector<uint8_t> orig((std::istreambuf_iterator<char>(f)), std::istreambuf_iterator<char>());
        if (orig.empty()) {
            std::fprintf(stderr, "%s: not readable\n", path.c_str());
            return 2;
        }
        std::mt19937 rng(seed);
        int ok = 0, rejected = 0, developed = 0, dev_rejected = 0, nan_results = 0;
        {
            nlg::develop::RawImage raw;
            std::string err;
            if (!nlg::develop::read_dng_memory(orig.data(), orig.size(), raw, err))
                std::fprintf(stderr, "%s: unmodified file not readable: %s\n", path.c_str(), err.c_str());
        }
        for (int it = 0; it < iterations; ++it) {
            std::vector<uint8_t> data = orig;
            // 1 … 16 flips; most of them in the first 4 KB, where header and IFDs (tags, offsets, counts) lie
            const int flips = 1 + int(rng() % 16);
            for (int k = 0; k < flips; ++k) {
                const size_t span = rng() % 4 ? std::min<size_t>(4096, data.size()) : data.size();
                const size_t at = rng() % span;
                switch (rng() % 4) {
                    case 0: data[at] ^= uint8_t(1u << (rng() % 8)); break;  // one bit
                    case 1: data[at] = uint8_t(rng()); break;               // random byte
                    case 2: data[at] = 0xFF; break;                         // extreme values
                    default: data[at] = 0x00; break;
                }
            }
            if (rng() % 16 == 0) data.resize(rng() % data.size());  // truncated file
            nlg::develop::RawImage raw;
            std::string err;
            if (!nlg::develop::read_dng_memory(data.data(), data.size(), raw, err)) {
                ++rejected;
                continue;
            }
            ++ok;
            // Raw stage behind the reader, only for small images (the test files are; keeps the loop fast)
            if (uint64_t(raw.width) * uint64_t(raw.height) > (uint64_t(4) << 20)) continue;
            nlg::develop::Scene scene;
            if (!nlg::develop::develop_scene(raw, nlg::develop::Meter::Center, scene, err, 256)) {
                ++dev_rejected;
                continue;
            }
            ++developed;
            if (scene.xyz.size() != size_t(scene.width) * size_t(scene.height) * 3) {
                std::fprintf(stderr, "%s: iteration %d: xyz has %zu values for %d x %d\n", path.c_str(), it,
                             scene.xyz.size(), scene.width, scene.height);
                return 1;
            }
            for (float v : scene.xyz)
                if (!std::isfinite(v)) {
                    ++nan_results;
                    break;
                }
        }
        std::printf("%s: %d iterations, %d read, %d rejected; %d developed, %d develop errors, %d with non-finite "
                    "values; no crash\n",
                    path.c_str(), iterations, ok, rejected, developed, dev_rejected, nan_results);
    }
    return 0;
}
