#include "develop/icc.h"

#include <cmath>
#include <cstring>
#include <string>

namespace nlg::develop {
namespace {

struct Primaries {
    double rx, ry, gx, gy, bx, by;
};
constexpr double kD65x = 0.3127, kD65y = 0.3290;

Primaries primaries(OutputSpace s) {
    if (s == OutputSpace::DisplayP3) return {0.680, 0.320, 0.265, 0.690, 0.150, 0.060};
    return {0.640, 0.330, 0.300, 0.600, 0.150, 0.060};  // sRGB / BT.709
}

std::array<double, 3> xy_to_xyz(double x, double y) { return {x / y, 1.0, (1.0 - x - y) / y}; }

// Bradford adaptation D65 → D50 (ICC PCS)
Mat3d bradford_d65_to_d50() {
    const Mat3d b{{{0.8951, 0.2664, -0.1614}, {-0.7502, 1.7135, 0.0367}, {0.0389, -0.0685, 1.0296}}};
    const std::array<double, 3> d50{0.9642, 1.0, 0.8249};
    const auto src = mul(b, xy_to_xyz(kD65x, kD65y)), dst = mul(b, d50);
    Mat3d diag{};
    for (int k = 0; k < 3; ++k) diag[k][k] = dst[k] / src[k];
    return mul(mul(inverse(b), diag), b);
}

// --- Writing ICC (big endian) --------------------------------------------------------------------------------
void u32(std::vector<uint8_t>& b, uint32_t v) {
    for (int s = 24; s >= 0; s -= 8) b.push_back(uint8_t(v >> s));
}
void u16(std::vector<uint8_t>& b, uint16_t v) {
    b.push_back(uint8_t(v >> 8));
    b.push_back(uint8_t(v));
}
void sig(std::vector<uint8_t>& b, const char* s) { b.insert(b.end(), s, s + 4); }
void s15(std::vector<uint8_t>& b, double v) { u32(b, uint32_t(int32_t(std::lround(v * 65536.0)))); }

std::vector<uint8_t> tag_xyz(const std::array<double, 3>& v) {
    std::vector<uint8_t> t;
    sig(t, "XYZ ");
    u32(t, 0);
    for (double c : v) s15(t, c);
    return t;
}

std::vector<uint8_t> tag_mluc(const std::string& ascii) {
    std::vector<uint8_t> t;
    sig(t, "mluc");
    u32(t, 0);
    u32(t, 1);   // one entry
    u32(t, 12);  // size of the entry
    sig(t, "enUS");
    u32(t, uint32_t(ascii.size() * 2));
    u32(t, 28);  // offset of the characters from the tag start
    for (char c : ascii) u16(t, uint16_t(uint8_t(c)));
    return t;
}

std::vector<uint8_t> tag_para_srgb() {  // type 3: Y = (aX + b)^g for X ≥ d, otherwise cX
    std::vector<uint8_t> t;
    sig(t, "para");
    u32(t, 0);
    u16(t, 3);
    u16(t, 0);
    s15(t, 2.4);
    s15(t, 1.0 / 1.055);
    s15(t, 0.055 / 1.055);
    s15(t, 1.0 / 12.92);
    s15(t, 0.04045);
    return t;
}

std::vector<uint8_t> tag_sf32(const Mat3d& m) {
    std::vector<uint8_t> t;
    sig(t, "sf32");
    u32(t, 0);
    for (int r = 0; r < 3; ++r)
        for (int c = 0; c < 3; ++c) s15(t, m[r][c]);
    return t;
}

}  // namespace

Mat3d rgb_to_xyz(OutputSpace space) {
    const Primaries p = primaries(space);
    const auto r = xy_to_xyz(p.rx, p.ry), g = xy_to_xyz(p.gx, p.gy), b = xy_to_xyz(p.bx, p.by);
    const Mat3d m{{{r[0], g[0], b[0]}, {r[1], g[1], b[1]}, {r[2], g[2], b[2]}}};
    const auto s = mul(inverse(m), xy_to_xyz(kD65x, kD65y));
    Mat3d out{};
    for (int i = 0; i < 3; ++i)
        for (int j = 0; j < 3; ++j) out[i][j] = m[i][j] * s[j];
    return out;
}

Mat3d srgb_to_space(OutputSpace space) {
    return mul(inverse(rgb_to_xyz(space)), rgb_to_xyz(OutputSpace::Srgb));
}

std::vector<uint8_t> icc_profile(OutputSpace space) {
    const Mat3d chad = bradford_d65_to_d50();
    const Mat3d col = mul(chad, rgb_to_xyz(space));  // chromaticities of the primaries in the PCS (D50)
    const std::string name = space == OutputSpace::DisplayP3 ? "Display P3 (NLG)" : "sRGB (NLG)";
    struct Tag {
        const char* sig;
        std::vector<uint8_t> data;
    };
    std::vector<Tag> tags = {
        {"desc", tag_mluc(name)},
        {"cprt", tag_mluc("No copyright, use freely")},
        {"wtpt", tag_xyz({0.9642, 1.0, 0.8249})},
        {"rXYZ", tag_xyz({col[0][0], col[1][0], col[2][0]})},
        {"gXYZ", tag_xyz({col[0][1], col[1][1], col[2][1]})},
        {"bXYZ", tag_xyz({col[0][2], col[1][2], col[2][2]})},
        {"rTRC", tag_para_srgb()},
        {"chad", tag_sf32(chad)},
    };
    // Tag table: g/bTRC point to the same data as rTRC
    const uint32_t table = 4 + 12 * uint32_t(tags.size() + 2);
    std::vector<uint8_t> body;
    std::vector<std::array<uint32_t, 3>> entries;  // signature (as index), offset, size
    uint32_t offset = 128 + table;
    std::vector<uint8_t> tagdata;
    uint32_t trc_off = 0, trc_size = 0;
    std::vector<std::pair<std::string, std::array<uint32_t, 2>>> list;
    for (const Tag& t : tags) {
        while ((offset + tagdata.size()) % 4) tagdata.push_back(0);
        const uint32_t off = offset + uint32_t(tagdata.size()), size = uint32_t(t.data.size());
        tagdata.insert(tagdata.end(), t.data.begin(), t.data.end());
        list.push_back({t.sig, {off, size}});
        if (std::string(t.sig) == "rTRC") trc_off = off, trc_size = size;
    }
    list.push_back({"gTRC", {trc_off, trc_size}});
    list.push_back({"bTRC", {trc_off, trc_size}});
    while ((offset + tagdata.size()) % 4) tagdata.push_back(0);
    const uint32_t total = offset + uint32_t(tagdata.size());

    std::vector<uint8_t> p;
    u32(p, total);
    u32(p, 0);            // preferred CMM
    u32(p, 0x04300000);   // Version 4.3
    sig(p, "mntr");
    sig(p, "RGB ");
    sig(p, "XYZ ");
    for (int i = 0; i < 6; ++i) u16(p, i == 0 ? 2026 : 1);  // date (fixed, so files stay reproducible)
    sig(p, "acsp");
    u32(p, 0);  // platform
    u32(p, 0);  // Flags
    u32(p, 0);  // manufacturer
    u32(p, 0);  // model
    u32(p, 0);
    u32(p, 0);  // attributes
    u32(p, 0);  // rendering intent: perceptual
    s15(p, 0.9642);
    s15(p, 1.0);
    s15(p, 0.8249);  // PCS white D50
    u32(p, 0);       // creator
    while (p.size() < 128) p.push_back(0);  // profile ID (0 = not computed) and reserved bytes
    u32(p, uint32_t(list.size()));
    for (const auto& [s, v] : list) {
        sig(p, s.c_str());
        u32(p, v[0]);
        u32(p, v[1]);
    }
    p.insert(p.end(), tagdata.begin(), tagdata.end());
    return p;
}

}  // namespace nlg::develop
