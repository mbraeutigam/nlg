// Uniforms of the screen print (modules/screen_print/stage.glsl):
// [0] = (on = amount > 0, amount, half width of the tone step (lightness), number of inks 2 or 3),
// [1] = (paper r, g, b, 0),
// [2] = (offset of stencil 2 x, y, stencil 3 x, y) as a fraction of the long side (36 mm),
// [3 + k] = ink k: (linear sRGB r, g, b, lightness threshold 1 − (k + 1) / (n + 1)).
// Ink colour: HSL (hue control, saturation 0.75, lightness by rank) → sRGB → linear. Same as modules/screen_print/lab.py.
#include <algorithm>
#include <cmath>

#include "film/film_pass.h"
#include "film/module.h"

namespace nlg::preview {

namespace {
constexpr float kScreenPrintPaper[3] = {0.88f, 0.87f, 0.84f};
constexpr float kScreenPrintSat = 0.75f;
constexpr float kScreenPrintLight[2][3] = {{0.62f, 0.30f, 0.0f}, {0.70f, 0.48f, 0.28f}};  // HSL lightness, 2 or 3 inks
// Direction of the register error of stencils 2 and 3 (stencil 1 is the reference)
constexpr float kScreenPrintDir[2][2] = {{0.8f, 0.6f}, {-0.6f, 0.8f}};

float screen_print_decode(float v) {
    return v <= 0.04045f ? v / 12.92f : std::pow((v + 0.055f) / 1.055f, 2.4f);
}

void screen_print_hsl(float hue_deg, float l, float* rgb) {
    const float h = std::fmod(hue_deg, 360.0f) / 60.0f;
    const float c = (1.0f - std::fabs(2.0f * l - 1.0f)) * kScreenPrintSat;
    const float x = c * (1.0f - std::fabs(std::fmod(h, 2.0f) - 1.0f));
    const float m = l - 0.5f * c;
    float r = 0.0f, g = 0.0f, b = 0.0f;
    if (h < 1.0f) {
        r = c;
        g = x;
    } else if (h < 2.0f) {
        r = x;
        g = c;
    } else if (h < 3.0f) {
        g = c;
        b = x;
    } else if (h < 4.0f) {
        g = x;
        b = c;
    } else if (h < 5.0f) {
        r = x;
        b = c;
    } else {
        r = c;
        b = x;
    }
    rgb[0] = screen_print_decode(r + m);
    rgb[1] = screen_print_decode(g + m);
    rgb[2] = screen_print_decode(b + m);
}
}  // namespace

void pack_screen_print(const FilmSettings& s, const ModuleFrame&, float (*v)[4]) {
    for (int k = 0; k < 6; ++k)
        for (int i = 0; i < 4; ++i) v[k][i] = 0.0f;
    const float amount = std::clamp(s.screen_print_amount, kMin_screen_print_amount, kMax_screen_print_amount);
    if (!(amount > 0.0f)) return;
    const int n = std::clamp(s.screen_print_inks, kMin_screen_print_inks, kMax_screen_print_inks) > 2.5f ? 3 : 2;
    const float reg =
        std::clamp(s.screen_print_register_um, kMin_screen_print_register_um, kMax_screen_print_register_um) / 36000.0f;
    v[0][0] = 1.0f;
    v[0][1] = amount;
    v[0][2] = std::max(std::clamp(s.screen_print_softness, kMin_screen_print_softness, kMax_screen_print_softness), 0.005f);
    v[0][3] = static_cast<float>(n);
    for (int c = 0; c < 3; ++c) v[1][c] = kScreenPrintPaper[c];
    v[2][0] = kScreenPrintDir[0][0] * reg;
    v[2][1] = kScreenPrintDir[0][1] * reg;
    v[2][2] = kScreenPrintDir[1][0] * reg;
    v[2][3] = kScreenPrintDir[1][1] * reg;
    const float hues[3] = {std::clamp(s.screen_print_hue_first, kMin_screen_print_hue_first, kMax_screen_print_hue_first),
                           std::clamp(s.screen_print_hue_second, kMin_screen_print_hue_second, kMax_screen_print_hue_second),
                           std::clamp(s.screen_print_hue_third, kMin_screen_print_hue_third, kMax_screen_print_hue_third)};
    for (int k = 0; k < n; ++k) {
        screen_print_hsl(hues[k], kScreenPrintLight[n - 2][k], v[3 + k]);
        v[3 + k][3] = 1.0f - static_cast<float>(k + 1) / static_cast<float>(n + 1);
    }
}

}  // namespace nlg::preview
