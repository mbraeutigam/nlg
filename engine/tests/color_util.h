// Shared helpers of the parity tests: read float and JSON files, linear sRGB → CIELAB, CIEDE2000.
#pragma once

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <fstream>
#include <iterator>
#include <string>
#include <vector>

#include "util/json.h"

namespace nlg::test {

// Prints the provenance of recorded reference images (BASELINE.txt, written by run_tests.sh on record): commit,
// dirty flag, device, date. Without the file the images come from an unknown commit.
inline void print_baseline(const std::string& path) {
    std::ifstream f(path);
    if (!f) {
        std::printf("    Baseline: unknown (%s is missing)\n", path.c_str());
        return;
    }
    for (std::string line; std::getline(f, line);) std::printf("    Baseline: %s\n", line.c_str());
}

inline bool read_floats(const std::string& path, std::vector<float>& out) {
    std::ifstream f(path, std::ios::binary);
    if (!f) return false;
    f.seekg(0, std::ios::end);
    const auto bytes = static_cast<size_t>(f.tellg());
    if (bytes % sizeof(float) != 0) return false;  // truncated file
    out.resize(bytes / sizeof(float));
    f.seekg(0);
    f.read(reinterpret_cast<char*>(out.data()), static_cast<std::streamsize>(out.size() * sizeof(float)));
    return static_cast<bool>(f);
}

// Reads and parses a JSON file; for a missing file or invalid JSON returns false with a message in error
inline bool read_json(const std::string& path, nlg::json::Value& out, std::string& error) {
    std::ifstream f(path);
    if (!f) return error = path + " is missing", false;
    const std::string text((std::istreambuf_iterator<char>(f)), std::istreambuf_iterator<char>());
    return nlg::json::parse(text, out, error);
}

// linear sRGB → CIELAB (D65)
inline void to_lab(const float* rgb, double lab[3]) {
    const double r = std::max(0.0f, rgb[0]), g = std::max(0.0f, rgb[1]), b = std::max(0.0f, rgb[2]);
    const double x = (0.4124 * r + 0.3576 * g + 0.1805 * b) / 0.95047;
    const double y = 0.2126 * r + 0.7152 * g + 0.0722 * b;
    const double z = (0.0193 * r + 0.1192 * g + 0.9505 * b) / 1.08883;
    auto fn = [](double t) { return t > 216.0 / 24389.0 ? std::cbrt(t) : (24389.0 / 27.0 * t + 16.0) / 116.0; };
    const double fx = fn(x), fy = fn(y), fz = fn(z);
    lab[0] = 116 * fy - 16;
    lab[1] = 500 * (fx - fy);
    lab[2] = 200 * (fy - fz);
}

// CIEDE2000 (Sharma, Wu, Dalal 2005)
inline double delta_e2000(const double l1[3], const double l2[3]) {
    const double pi = 3.14159265358979323846;
    const double c1 = std::hypot(l1[1], l1[2]), c2 = std::hypot(l2[1], l2[2]);
    const double cb = 0.5 * (c1 + c2);
    const double g = 0.5 * (1 - std::sqrt(std::pow(cb, 7) / (std::pow(cb, 7) + std::pow(25.0, 7))));
    const double a1 = (1 + g) * l1[1], a2 = (1 + g) * l2[1];
    const double cp1 = std::hypot(a1, l1[2]), cp2 = std::hypot(a2, l2[2]);
    auto hue = [&](double a, double b) {
        if (a == 0 && b == 0) return 0.0;
        double h = std::atan2(b, a) * 180 / pi;
        return h < 0 ? h + 360 : h;
    };
    const double h1 = hue(a1, l1[2]), h2 = hue(a2, l2[2]);
    const double dl = l2[0] - l1[0], dc = cp2 - cp1;
    double dh = 0;
    if (cp1 * cp2 != 0) {
        dh = h2 - h1;
        if (dh > 180) dh -= 360;
        else if (dh < -180) dh += 360;
    }
    const double dH = 2 * std::sqrt(cp1 * cp2) * std::sin(dh * pi / 360);
    const double lb = 0.5 * (l1[0] + l2[0]), cpb = 0.5 * (cp1 + cp2);
    double hb = h1 + h2;
    if (cp1 * cp2 != 0) {
        if (std::fabs(h1 - h2) > 180) hb = (h1 + h2 < 360) ? 0.5 * (h1 + h2 + 360) : 0.5 * (h1 + h2 - 360);
        else hb = 0.5 * (h1 + h2);
    }
    const double t = 1 - 0.17 * std::cos((hb - 30) * pi / 180) + 0.24 * std::cos(2 * hb * pi / 180) +
                     0.32 * std::cos((3 * hb + 6) * pi / 180) - 0.20 * std::cos((4 * hb - 63) * pi / 180);
    const double dtheta = 30 * std::exp(-std::pow((hb - 275) / 25, 2));
    const double rc = 2 * std::sqrt(std::pow(cpb, 7) / (std::pow(cpb, 7) + std::pow(25.0, 7)));
    const double sl = 1 + 0.015 * std::pow(lb - 50, 2) / std::sqrt(20 + std::pow(lb - 50, 2));
    const double sc = 1 + 0.045 * cpb, sh = 1 + 0.015 * cpb * t;
    const double rt = -std::sin(2 * dtheta * pi / 180) * rc;
    return std::sqrt(std::pow(dl / sl, 2) + std::pow(dc / sc, 2) + std::pow(dH / sh, 2) + rt * (dc / sc) * (dH / sh));
}

}  // namespace nlg::test
