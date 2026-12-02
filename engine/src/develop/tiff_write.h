// TIFF header with one IFD (little endian) for the TIFF output (output.cpp) and merged DNGs (merge.cpp).
#pragma once

#include <algorithm>
#include <cstdint>
#include <vector>

namespace nlg::develop {

struct TiffEntry {
    int tag, type;
    uint32_t count;
    std::vector<uint8_t> payload;  // values in little endian
};

// Header "II*", IFD from byte 8, values longer than 4 bytes behind the IFD (padded to even length). Sorts the entries
// in the argument by tag. The caller appends the image data; its offset is the length of the header.
inline std::vector<uint8_t> tiff_head(std::vector<TiffEntry>& entries) {
    auto put16 = [](std::vector<uint8_t>& b, uint16_t v) { b.insert(b.end(), {uint8_t(v), uint8_t(v >> 8)}); };
    auto put32 = [](std::vector<uint8_t>& b, uint32_t v) {
        b.insert(b.end(), {uint8_t(v), uint8_t(v >> 8), uint8_t(v >> 16), uint8_t(v >> 24)});
    };
    std::sort(entries.begin(), entries.end(), [](const TiffEntry& a, const TiffEntry& b) { return a.tag < b.tag; });
    const uint32_t header = 8, ifd_size = 2 + 12 * uint32_t(entries.size()) + 4;
    std::vector<uint8_t> out = {'I', 'I', 42, 0, 8, 0, 0, 0}, extra;
    put16(out, uint16_t(entries.size()));
    for (const TiffEntry& e : entries) {
        put16(out, uint16_t(e.tag));
        put16(out, uint16_t(e.type));
        put32(out, e.count);
        if (e.payload.size() <= 4) {
            std::vector<uint8_t> v = e.payload;
            v.resize(4, 0);
            out.insert(out.end(), v.begin(), v.end());
        } else {
            put32(out, uint32_t(header + ifd_size + extra.size()));
            extra.insert(extra.end(), e.payload.begin(), e.payload.end());
            if (e.payload.size() % 2) extra.push_back(0);
        }
    }
    put32(out, 0);
    out.insert(out.end(), extra.begin(), extra.end());
    return out;
}

}  // namespace nlg::develop
