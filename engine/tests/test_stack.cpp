// Long exposure (docs/25 §7): mean, light trails and alignment via the public LongStack API.
// The basis is a real DNG (structure and texture of a scene); the frames are derived from it with black 0, white 65535.
#include <algorithm>
#include <cmath>
#include <fstream>
#include <iterator>
#include <random>

#include "develop/merge.h"
#include "develop/raw.h"
#include "develop/tiff_write.h"
#include "nlg_test.h"

using namespace nlg::develop;

namespace {

// Lab reference, otherwise a camera DNG (e.g. copied from the device to /data/local/tmp/nlg_data/stack/input.dng)
std::string reference_dng() {
    for (const char* p : {"/data/local/tmp/nlg_data/raw_ref/rggb_d65/input.dng", "/data/local/tmp/nlg_data/stack/input.dng"})
        if (std::ifstream(p)) return p;
    return {};
}

struct Frame {
    std::vector<uint16_t> raw;
    int w = 0, h = 0;
};

// Frame from normalized values value(y, x)
template <class F>
Frame make_frame(int w, int h, const F& value) {
    Frame f{std::vector<uint16_t>(size_t(w) * h), w, h};
    for (int y = 0; y < h; ++y)
        for (int x = 0; x < w; ++x)
            f.raw[size_t(y) * w + x] = uint16_t(std::lround(std::clamp(value(y, x), 0.0f, 1.0f) * 65535.0f));
    return f;
}

const float kBlack[4] = {0, 0, 0, 0};
constexpr float kWhite = 65535.0f;

bool add(LongStack& st, const Frame& f) {
    std::string err;
    const bool ok = st.add(f.raw.data(), f.w, f.h, f.w, kBlack, kWhite, err);
    CHECK_MSG(ok, err);
    return ok;
}

// Small uncompressed CFA DNG (16 bit, black 0, white 65535) with the values value(y, x) in 0 … 1; cfa: CFAPattern
// (0 R, 1 G, 2 B)
template <class F>
void write_dng(const std::string& path, int w, int h, const std::vector<uint8_t>& cfa, const F& value,
               bool exposure = false) {  // exposure: with 1/50 s at ISO 250
    auto le = [](std::vector<uint32_t> v, int bytes) {
        std::vector<uint8_t> b;
        for (uint32_t x : v)
            for (int i = 0; i < bytes; ++i) b.push_back(uint8_t(x >> (8 * i)));
        return b;
    };
    auto lng = [&](int tag, std::vector<uint32_t> v) { return TiffEntry{tag, 4, uint32_t(v.size()), le(v, 4)}; };
    auto sht = [&](int tag, std::vector<uint32_t> v) { return TiffEntry{tag, 3, uint32_t(v.size()), le(v, 2)}; };
    std::vector<TiffEntry> e = {lng(254, {0}), lng(256, {uint32_t(w)}), lng(257, {uint32_t(h)}), sht(258, {16}),
                                sht(259, {1}), sht(262, {32803}), lng(273, {0}), sht(277, {1}), lng(278, {uint32_t(h)}),
                                lng(279, {uint32_t(w) * uint32_t(h) * 2}), sht(33421, {2, 2}),
                                TiffEntry{33422, 1, uint32_t(cfa.size()), cfa}, lng(50714, {0}), lng(50717, {65535})};
    if (exposure) {
        e.push_back(TiffEntry{33434, 5, 1, le({1, 50}, 4)});
        e.push_back(sht(34855, {250}));
    }
    std::vector<uint8_t> head = tiff_head(e);
    for (TiffEntry& t : e)
        if (t.tag == 273) t = lng(273, {uint32_t(head.size())});
    head = tiff_head(e);
    for (int y = 0; y < h; ++y)
        for (int x = 0; x < w; ++x) {
            const uint16_t v = uint16_t(std::lround(std::clamp(value(y, x), 0.0f, 1.0f) * 65535.0f));
            head.push_back(uint8_t(v));
            head.push_back(uint8_t(v >> 8));
        }
    std::ofstream(path, std::ios::binary).write(reinterpret_cast<const char*>(head.data()), std::streamsize(head.size()));
}

// Deviation from the reference in the interior (margin 64 raw pixels): mean and standard deviation
void residual(const RawImage& out, const RawImage& ref, double& mean, double& sd) {
    double s = 0, s2 = 0;
    size_t n = 0;
    for (int y = 64; y < ref.height - 64; y += 3)
        for (int x = 64; x < ref.width - 64; x += 3) {
            const double d = double(out.cfa[size_t(y) * ref.width + x]) - ref.cfa[size_t(y) * ref.width + x];
            s += d;
            s2 += d * d;
            ++n;
        }
    mean = s / double(n);
    sd = std::sqrt(std::max(0.0, s2 / double(n) - mean * mean));
}

}  // namespace

// N identical frames yield the image; noise drops with the mean of N frames ≈ 1/√N
TEST(stack_mean) {
    const std::string path = reference_dng();
    if (path.empty()) SKIP_OPTIONAL("no reference DNG (private data)");
    RawImage ref;
    std::string err;
    CHECK_MSG(read_dng(path, ref, err), err);
    const int w = ref.width, h = ref.height;
    const auto at = [&](int y, int x) { return ref.cfa[size_t(y) * w + x]; };

    LongStack same;
    CHECK_MSG(same.begin(path, false, false, err), err);
    const Frame copy = make_frame(w, h, at);
    for (int i = 0; i < 3; ++i) add(same, copy);
    StackInfo info;
    const std::string out_same = "/data/local/tmp/nlg_test_stack_same.dng";
    CHECK_MSG(same.finish(out_same, info, err), err);
    CHECK(info.frames == 4);
    RawImage a;
    CHECK_MSG(read_dng(out_same, a, err), err);
    double mean = 0, sd = 0;
    residual(a, ref, mean, sd);
    std::printf("    identical frames: deviation %.2e ± %.2e\n", mean, sd);
    CHECK(std::fabs(mean) < 1e-4 && sd < 1e-4);

    // Noise σ in the subsequent frames, the first (reference) without: remainder ≈ σ·√(N−1)/N
    const double sigma = 0.02;
    const int n = 9;
    std::mt19937 rng(7);
    std::normal_distribution<float> noise(0.0f, float(sigma));
    LongStack noisy;
    CHECK_MSG(noisy.begin(path, false, false, err), err);
    for (int i = 1; i < n; ++i) add(noisy, make_frame(w, h, [&](int y, int x) { return at(y, x) + noise(rng); }));
    const std::string out_noisy = "/data/local/tmp/nlg_test_stack_noisy.dng";
    CHECK_MSG(noisy.finish(out_noisy, info, err), err);
    RawImage b;
    CHECK_MSG(read_dng(out_noisy, b, err), err);
    residual(b, ref, mean, sd);
    const double expected = sigma * std::sqrt(double(n - 1)) / n;
    std::printf("    Noise: %.4f, expected ≈ %.4f (one frame %.4f)\n", sd, expected, sigma);
    CHECK(sd > 0.7 * expected && sd < 1.3 * expected);
}

// A moving bright dot becomes a bright line with light trails, in the plain mean it stays faint
TEST(stack_trails) {
    const std::string path = reference_dng();
    if (path.empty()) SKIP_OPTIONAL("no reference DNG (private data)");
    RawImage ref;
    std::string err;
    CHECK_MSG(read_dng(path, ref, err), err);
    const int w = ref.width, h = ref.height;
    // Dots in the middle strip, spacing by image width (lab DNG is smaller than a camera image)
    const int y0 = h / 2, steps = 8, block = 8, gap = std::max(2 * block, (w / 2) / steps);
    const auto frame_with_point = [&](int i) {
        return make_frame(w, h, [&](int y, int x) {
            const int px = w / 4 + i * gap;
            const bool lit = y >= y0 && y < y0 + block && x >= px && x < px + block;
            return lit ? 1.0f : ref.cfa[size_t(y) * w + x] * 0.1f;
        });
    };
    RawImage out[2];
    for (int trails = 0; trails < 2; ++trails) {
        LongStack st;
        CHECK_MSG(st.begin(path, trails == 1, false, err), err);
        for (int i = 0; i < steps; ++i) add(st, frame_with_point(i));
        StackInfo info;
        const std::string file = "/data/local/tmp/nlg_test_stack_trails" + std::to_string(trails) + ".dng";
        CHECK_MSG(st.finish(file, info, err), err);
        CHECK_MSG(read_dng(file, out[trails], err), err);
    }
    // Center of each dot: clearly brighter with trails, at least 0.6 of the distance to full light
    double min_gain = 1e9;
    for (int i = 0; i < steps; ++i) {
        const size_t p = size_t(y0 + block / 2) * w + w / 4 + i * gap + block / 2;
        const double mean = out[0].cfa[p], with = out[1].cfa[p];
        min_gain = std::min(min_gain, (with - mean) / std::max(1.0 - mean, 1e-6));
    }
    std::printf("    Trail: smallest share of the peak light %.2f (target 0.6)\n", min_gain);
    CHECK(min_gain > 0.55 && min_gain < 0.65);
}

// A shifted frame is shifted back: mean shift as specified, result like the reference
TEST(stack_align) {
    const std::string path = reference_dng();
    if (path.empty()) SKIP_OPTIONAL("no reference DNG (private data)");
    RawImage ref;
    std::string err;
    CHECK_MSG(read_dng(path, ref, err), err);
    const int w = ref.width, h = ref.height;
    // Shifts at most an eighth of the short side (small lab DNGs)
    const int lim = std::min(w, h) / 8;
    for (const auto& s : {std::pair{6, -10}, std::pair{-40, 24}, std::pair{100, 70}}) {
        if (std::abs(s.first) > lim || std::abs(s.second) > lim) continue;
        const int dy = s.first, dx = s.second;
        // new frame = reference shifted by (dy, dx); the stack must read at (y + dy, x + dx)
        const Frame f = make_frame(w, h, [&](int y, int x) {
            return ref.cfa[size_t(std::clamp(y - dy, 0, h - 1)) * w + std::clamp(x - dx, 0, w - 1)];
        });
        LongStack st;
        CHECK_MSG(st.begin(path, false, true, err), err);
        add(st, f);
        StackInfo info;
        const std::string file = "/data/local/tmp/nlg_test_stack_align.dng";
        CHECK_MSG(st.finish(file, info, err), err);
        const double expected = std::sqrt(double(dy) * dy + double(dx) * dx);
        std::printf("    Shift (%d, %d): found %.2f px, target %.2f px\n", dy, dx, info.mean_shift, expected);
        CHECK(std::fabs(info.mean_shift - expected) < 0.01);
        RawImage out;
        CHECK_MSG(read_dng(file, out, err), err);
        // Inside (margin larger than the shift): equal to the reference
        double sum = 0;
        size_t n = 0;
        const int m = std::min(160, std::min(w, h) / 4);  // margin larger than the shift, also with a small image
        for (int y = std::max(m, std::abs(dy) + 2); y < h - std::max(m, std::abs(dy) + 2); y += 5)
            for (int x = std::max(m, std::abs(dx) + 2); x < w - std::max(m, std::abs(dx) + 2); x += 5) {
                sum += std::fabs(double(out.cfa[size_t(y) * w + x]) - ref.cfa[size_t(y) * w + x]);
                ++n;
            }
        const double mean = sum / double(n);
        std::printf("    mean deviation inside %.2e\n", mean);
        CHECK(mean < 1e-4);
    }
}

// Burst modes (docs/50 C1): a shifted frame is moved back onto the first in whole quads and rewritten in place; a frame
// without a shift stays byte for byte the same file
TEST(burst_align) {
    const int w = 256, h = 256;
    // Value noise: random values on a 6-pixel grid, interpolated bilinearly (no period, so no false match)
    constexpr int kCell = 6, kGrid = 64;
    std::vector<float> grid(size_t(kGrid) * kGrid);
    std::mt19937 rng(7);
    std::uniform_real_distribution<float> uni(0.15f, 0.65f);
    for (float& g : grid) g = uni(rng);
    auto texture = [&](float y, float x) {
        const float gy = std::clamp(y + 64.0f, 0.0f, float(kGrid * kCell - kCell - 1)) / kCell;
        const float gx = std::clamp(x + 64.0f, 0.0f, float(kGrid * kCell - kCell - 1)) / kCell;
        const int iy = int(gy), ix = int(gx);
        const float fy = gy - float(iy), fx = gx - float(ix);
        auto at = [&](int j, int i) { return grid[size_t(j) * kGrid + i]; };
        return (at(iy, ix) * (1 - fx) + at(iy, ix + 1) * fx) * (1 - fy) +
               (at(iy + 1, ix) * (1 - fx) + at(iy + 1, ix + 1) * fx) * fy;
    };
    const int dy = 6, dx = -10;  // the frame shows the scene moved by (dy, dx) raw pixels
    const std::string a = "/data/local/tmp/nlg_burst_a.dng", b = "/data/local/tmp/nlg_burst_b.dng",
                      c = "/data/local/tmp/nlg_burst_c.dng";
    write_dng(a, w, h, {0, 1, 1, 2}, [&](int y, int x) { return texture(float(y), float(x)); });
    write_dng(b, w, h, {0, 1, 1, 2}, [&](int y, int x) { return texture(float(y - dy), float(x - dx)); }, true);
    write_dng(c, w, h, {0, 1, 1, 2}, [&](int y, int x) { return texture(float(y), float(x)); });
    auto bytes = [](const std::string& p) {
        std::ifstream f(p, std::ios::binary);
        return std::vector<char>(std::istreambuf_iterator<char>(f), std::istreambuf_iterator<char>());
    };
    const std::vector<char> c_before = bytes(c);
    std::vector<std::pair<int, int>> shifts;
    std::string err;
    CHECK_MSG(align_burst_dngs({a, b, c}, 0, shifts, err), err);
    std::printf("    shifts (%d, %d) (%d, %d) (%d, %d)\n", shifts[0].first, shifts[0].second, shifts[1].first,
                shifts[1].second, shifts[2].first, shifts[2].second);
    CHECK(shifts[0] == std::make_pair(0, 0));
    CHECK(shifts[1] == std::make_pair(dy, dx));
    CHECK(shifts[2] == std::make_pair(0, 0));
    CHECK(bytes(c) == c_before);
    RawImage ra, rb;
    CHECK_MSG(read_dng(a, ra, err) && read_dng(b, rb, err), err);
    double worst = 0.0;
    for (int y = 32; y < h - 32; ++y)
        for (int x = 32; x < w - 32; ++x)
            worst = std::max(worst, std::fabs(double(rb.cfa[size_t(y) * w + x]) - ra.cfa[size_t(y) * w + x]));
    std::printf("    largest deviation inside after the alignment %.2e\n", worst);
    CHECK(worst < 1e-3);  // 16-bit rounding of both files
    // Exposure time and ISO stay in the rewritten frame (brightness of the folded burst, docs/50 #41 to #45)
    CHECK(rb.tags[33434].size() == 1 && std::fabs(rb.tags[33434][0] - 0.02) < 1e-6);
    CHECK(rb.tags[34855].size() == 1 && rb.tags[34855][0] == 250.0);
}

// Frames of another size or another CFA pattern are rejected: burst merge in memory and frame by frame, HDR bracket
TEST(merge_rejects_other_size_or_cfa) {
    const auto texture = [](int y, int x) { return 0.2f + 0.1f * float((x * 7 + y * 13) % 17) / 17.0f; };
    const std::string a = "/data/local/tmp/nlg_merge_a.dng", wide = "/data/local/tmp/nlg_merge_wide.dng",
                      grbg = "/data/local/tmp/nlg_merge_grbg.dng", out = "/data/local/tmp/nlg_merge_mismatch_out.dng";
    write_dng(a, 64, 64, {0, 1, 1, 2}, texture);
    write_dng(wide, 96, 64, {0, 1, 1, 2}, texture);
    write_dng(grbg, 64, 64, {1, 0, 2, 1}, texture);
    std::string err;
    MergeInfo mi;
    BracketInfo bi;
    CHECK_MSG(merge_dngs({a, a}, 0, out, mi, err), err);  // same frames pass
    for (const std::string& other : {wide, grbg}) {
        for (int max_in_memory : {kMergeInMemory, 1}) {  // 1: frame-by-frame path
            err.clear();
            CHECK(!merge_dngs({a, other}, 0, out, mi, err, max_in_memory) && err.find("differ") != std::string::npos);
        }
        err.clear();
        CHECK(!merge_bracket_dngs({a, other}, {1.0, 0.5}, 0, out, false, bi, err) &&
              err.find("differ") != std::string::npos);
    }
}

// LongStack::add rejects a row stride smaller than the width
TEST(stack_rejects_short_row_stride) {
    const std::string a = "/data/local/tmp/nlg_stack_stride.dng";
    write_dng(a, 64, 64, {0, 1, 1, 2}, [](int, int) { return 0.3f; });
    LongStack st;
    std::string err;
    CHECK_MSG(st.begin(a, false, false, err), err);
    const Frame f = make_frame(64, 64, [](int, int) { return 0.3f; });
    err.clear();
    CHECK(!st.add(f.raw.data(), f.w, f.h, f.w - 2, kBlack, kWhite, err) && !err.empty());
    CHECK(add(st, f));
}
