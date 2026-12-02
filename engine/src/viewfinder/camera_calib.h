#pragma once

#include <array>
#include <vector>

namespace nlg::viewfinder {

// Camera calibration of the viewfinder against the raw (docs/22 §6.1): the viewfinder assumes the camera image is
// sRGB/D65, but the camera's image processing bends the dark tones (on the Pixel 30–50% too little green in the shadows).
// The class compares the metering grid of the viewfinder (linear RGB per cell) with the grid of the same frame from the
// raw (also linear sRGB) and tracks a correction per channel in EV for each brightness step. Pure computation
// without GPU; the curve goes to the film shader as a table (FilmPass::set_camera_correction).
class CameraCalib {
public:
    static constexpr bool kApply = true;  // apply correction in the viewfinder (docs/22 §6.1)
    static constexpr int kBins = 12;       // brightness steps of the curve
    static constexpr float kLo = -11.0f;   // log2 of the brightness (Y) of the first step
    static constexpr float kStep = 1.0f;   // spacing of the steps in EV
    static constexpr int kMinCells = 20;   // cells per step from which it counts
    static constexpr int kMinPairCells = 200;  // calm cells per grid pair from which it counts
    static constexpr double kEdgeEv = 0.5;     // cell calm: neighbors deviate by at most this many EV
    static constexpr double kMaxEv = 1.5;      // correction per channel at most ± this many EV
    static constexpr double kUpdate = 0.25;    // weight of a new measurement in the moving value
    static constexpr int kFadeBins = 2;        // steps below the darkest measured one over which the correction fades to zero
    static constexpr double kApplyTauS = 0.7;  // time constant with which the applied curve follows the target (s)

    // correction per step and channel (R, G, B) in log2; the scene is multiplied by 2^value
    using Lut = std::array<std::array<float, 3>, kBins>;
    using Mat3 = std::array<std::array<double, 3>, 3>;

    // Matrix camera RGB → linear sRGB D65 like the development: white (neutral) via CAT16 to D65
    static Mat3 camera_to_srgb(const Mat3& to_xyz, const std::array<double, 3>& neutral);

    void reset();  // discard measurement and applied curve (camera start)
    // A pair of grids (w × h cells, RGB linear) of the same frame; true if at least one step was newly measured
    bool add(const std::vector<float>& view, const std::vector<float>& raw, int w, int h);
    // Curve currently acting in the shader (runs from the identity to target() with step())
    const Lut& applied() const { return applied_; }
    bool active() const { return any_; }  // something already measured
    void step(double dt);  // move the applied curve toward the target by dt seconds (smooth, no jumps)
    Lut target() const;  // measured curve; steps without data take over the nearest measured one

private:
    std::array<std::array<double, 3>, kBins> est_{};  // moving estimate per step and channel (log2)
    std::array<bool, kBins> seen_{};                   // step already measured
    bool any_ = false;
    Lut applied_{};
};

}  // namespace nlg::viewfinder
