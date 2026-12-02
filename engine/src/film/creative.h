// Creative blocks in the viewfinder (docs/13 §7): computation parts for baking on the device. Implementation of
// lab/nlglab/pack_creative.py and lab/nlglab/masks.py (masks in mm, origin image center, y up).
#pragma once

#include <array>
#include <cstdint>
#include <string>
#include <vector>

namespace nlg::preview::creative {

// SplitMix64 like masks.Rng in the lab: same number sequence, so light-leak shapes match.
class Rng {
public:
    explicit Rng(uint64_t seed) : state_(seed) {}
    uint64_t next();
    double uniform(double lo = 0.0, double hi = 1.0);
    int integers(int lo, int hi);  // [lo, hi)

private:
    uint64_t state_;
};

// Masks (H × W, rows from the top), values 0 … 1 or distance in mm
std::vector<double> light_leak(int h, int w, double um_per_px, const std::string& kind, const std::string& edge,
                               double size_mm, uint64_t seed);
std::vector<double> edge_falloff(int h, int w, double um_per_px, double width_mm, const std::string& edges);
std::vector<double> stroke(int h, int w, double um_per_px, const std::vector<std::array<double, 2>>& points,
                           double radius_mm, double edge_mm);

// Transmission of a graduated filter with `stops` stops (neutral, tabak, blau), 81 values; v_bar = ȳ(λ).
std::vector<double> tinted_density(double stops, const std::string& color, const std::vector<double>& v_bar);
// Spectrum of a toning (selen, sepia, eisenblau), normalized to 1 at 550 nm, 81 values.
std::vector<double> toner_spectrum(const std::string& toner);
// Silver density → (silver, toning, bluish cast of the paper white)
std::array<double, 3> toning_components(const std::string& toner, double strength, double bleach, double d);
// Development curve after Nietz (k = 3): share of the final density after the time fraction τ
double develop_partial(double tau);
// B&W paper: density from four exposures (00 hard, 00 soft, 5 hard, 5 soft) and the times
double paper_density(const double ex[4], double t00, double t5, double dmax, double gamma_hard, double gamma_soft);

}  // namespace nlg::preview::creative
