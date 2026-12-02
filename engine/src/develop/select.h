// Order statistics of large float fields without a copy and without sorting (quantile of the exposure metering);
// delivers exactly the same values as copying plus std::nth_element.
#pragma once

#include <cstdint>
#include <cstring>
#include <vector>

#include "util/parallel.h"

namespace nlg::develop {

// Integer key with the same order as the number (also for negative values): for positive numbers the
// sign bit is set, for negative ones all bits are inverted (their bit pattern otherwise rises with the magnitude).
inline uint32_t order_key(float f) {
    uint32_t u;
    std::memcpy(&u, &f, 4);
    return (u & 0x80000000u) ? ~u : (u | 0x80000000u);
}

inline float order_value(uint32_t key) {
    const uint32_t u = (key & 0x80000000u) ? (key & 0x7FFFFFFFu) : ~key;
    float f;
    std::memcpy(&f, &u, 4);
    return f;
}

// k0th and k1th smallest value (0-based, like std::nth_element) of n numbers, value(i) delivers the i-th; no NaN.
// First pass: histogram over the upper 16 bits of the key. Second pass: histogram over the
// lower 16 bits, only for values in the two bins found in the first. Both passes run on all cores.
template <class Value>
void select2(size_t n, Value value, size_t k0, size_t k1, float& v0, float& v1) {
    constexpr int kBins = 1 << 16;
    const int parts = worker_count() * 2;
    std::vector<std::vector<uint32_t>> local(static_cast<size_t>(parts));
    std::vector<uint64_t> hist;
    auto count = [&](int bins, const auto& add) {
        parallel_rows(parts, [&](int p0, int p1) {
            for (int p = p0; p < p1; ++p) {
                std::vector<uint32_t>& hc = local[size_t(p)];
                hc.assign(size_t(bins), 0);
                const size_t a = n * size_t(p) / size_t(parts), b = n * size_t(p + 1) / size_t(parts);
                for (size_t i = a; i < b; ++i) add(hc, order_key(value(i)));
            }
        }, 1);
        hist.assign(size_t(bins), 0);
        for (const auto& hc : local)
            for (int b = 0; b < bins; ++b) hist[size_t(b)] += hc[size_t(b)];
    };
    auto find = [&](size_t k, size_t from, uint32_t& bin, size_t& rest) {
        size_t b = from;
        while (k >= hist[b]) k -= hist[b++];
        bin = uint32_t(b - from);
        rest = k;
    };
    count(kBins, [](std::vector<uint32_t>& hc, uint32_t u) { ++hc[u >> 16]; });
    uint32_t h0, h1;
    size_t r0, r1;
    find(k0, 0, h0, r0);
    find(k1, 0, h1, r1);
    count(2 * kBins, [h0, h1](std::vector<uint32_t>& hc, uint32_t u) {
        const uint32_t hi = u >> 16;
        if (hi == h0) ++hc[u & 0xFFFF];
        if (hi == h1) ++hc[kBins + (u & 0xFFFF)];
    });
    uint32_t l0, l1;
    size_t rest;
    find(r0, 0, l0, rest);
    find(r1, kBins, l1, rest);
    v0 = order_value((h0 << 16) | l0);
    v1 = order_value((h1 << 16) | l1);
}

}  // namespace nlg::develop
