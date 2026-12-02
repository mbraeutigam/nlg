// 3×3 matrices for color computations (raw, ICC, preview packs): product, matrix·vector and inverse via the adjugate.
// As templates over the element type, so every place computes in its previous type and in the same order.
#pragma once

#include <array>
#include <cmath>

namespace nlg::develop {

template <typename T>
using Mat3T = std::array<std::array<T, 3>, 3>;

using Mat3 = Mat3T<double>;
using Mat3d = Mat3T<double>;

// CAT16 (Li et al. 2017), XYZ → sRGB (IEC 61966-2-1) and white D65 (XYZ, Y = 1); shared by raw, packs and viewfinder
inline constexpr Mat3 kCat16{{{0.401288, 0.650173, -0.051461}, {-0.250268, 1.204414, 0.045854}, {-0.002079, 0.048952, 0.953127}}};
inline constexpr Mat3 kSrgbFromXyz{{{3.2404542, -1.5371385, -0.4985314}, {-0.9692660, 1.8760108, 0.0415560},
                                    {0.0556434, -0.2040259, 1.0572252}}};
inline constexpr std::array<double, 3> kD65{0.95047, 1.0, 1.08883};

template <typename T>
Mat3T<T> mul(const Mat3T<T>& a, const Mat3T<T>& b) {
    Mat3T<T> r{};
    for (int i = 0; i < 3; ++i)
        for (int j = 0; j < 3; ++j)
            for (int k = 0; k < 3; ++k) r[i][j] += a[i][k] * b[k][j];
    return r;
}

template <typename T>
std::array<T, 3> mul(const Mat3T<T>& a, const std::array<T, 3>& v) {
    return {a[0][0] * v[0] + a[0][1] * v[1] + a[0][2] * v[2], a[1][0] * v[0] + a[1][1] * v[1] + a[1][2] * v[2],
            a[2][0] * v[0] + a[2][1] * v[1] + a[2][2] * v[2]};
}

namespace detail {
template <typename T>
T det3(const Mat3T<T>& m) {
    const T a = m[0][0], b = m[0][1], c = m[0][2], d = m[1][0], e = m[1][1], f = m[1][2], g = m[2][0], h = m[2][1],
            i = m[2][2];
    return a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g);
}

template <typename T>
Mat3T<T> adjugate_div(const Mat3T<T>& m, T det) {
    const T a = m[0][0], b = m[0][1], c = m[0][2], d = m[1][0], e = m[1][1], f = m[1][2], g = m[2][0], h = m[2][1],
            i = m[2][2];
    return Mat3T<T>{{{(e * i - f * h) / det, (c * h - b * i) / det, (b * f - c * e) / det},
                     {(f * g - d * i) / det, (a * i - c * g) / det, (c * d - a * f) / det},
                     {(d * h - e * g) / det, (b * g - a * h) / det, (a * e - b * d) / det}}};
}
}  // namespace detail

// Inverse without check: a singular matrix yields Inf/NaN.
template <typename T>
Mat3T<T> inverse(const Mat3T<T>& m) {
    return detail::adjugate_div(m, detail::det3(m));
}

// Inverse with determinant check: false if |det| < min_det; r then stays unchanged.
template <typename T>
bool inverse_checked(const Mat3T<T>& m, Mat3T<T>& r, T min_det) {
    const T det = detail::det3(m);
    if (std::fabs(det) < min_det) return false;
    r = detail::adjugate_div(m, det);
    return true;
}

}  // namespace nlg::develop
