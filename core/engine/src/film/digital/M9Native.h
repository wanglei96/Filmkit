#pragma once

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <span>

namespace filmkit::digital::m9 {

inline constexpr int kWhite = 16383;
inline constexpr int kUnity = 16384;
inline constexpr int kCurveInputMax = 65535;
inline constexpr int kLevels = 5;
inline constexpr int kLutSize = 2050;
inline constexpr std::array<int, 13> kIso{160, 200, 250, 320, 400, 500, 640, 800,
                                          1000, 1280, 1600, 2000, 2500};
inline constexpr int kAssetSize = kIso.size() * kLevels + kIso.size() * kLutSize * 2;

// X300 ISO is continuous. Project onto the nearest M9 slot in exposure stops,
// extending the first and last slot outside the calibrated range. This choice
// only selects the sharpening table; it does not change the ISO tone group.
inline int sharpeningIsoSlot(int iso) {
  if (iso <= kIso.front()) return 0;
  if (iso >= kIso.back()) return kIso.size() - 1;
  const auto hi = std::upper_bound(kIso.begin(), kIso.end(), iso);
  return static_cast<int>(hi - kIso.begin()) - (iso * iso < *hi * *(hi - 1));
}

inline int sharpenAdjustment(int raw, int mode) {
  switch (mode) {
    case 1: raw >>= 2; break;
    case 2: raw >>= 1; break;
    case 3: break;
    case 4: raw *= 2; break;
    case 5: raw *= 4; break;
    case 6: raw = 3 * (raw >> 1); break;
    case 7: raw *= 3; break;
    default: return 0;
  }
  return std::clamp(raw, -2048, 2048);
}

struct WhiteBalance {
  std::array<int, 3> request{};
  int common = kUnity;
};

// Port the shared-gain and request packing portions of BF547 0xAB588 and
// 0xABA68. FilmKit supplies the green-normalized same-frame gains.
inline WhiteBalance whiteBalance(const float gains[3], bool normalize) {
  WhiteBalance result;
  std::array<int, 3> base{};
  for (int c = 0; c < 3; ++c) {
    const double gain = std::isfinite(gains[c]) ? gains[c] : 1.0;
    base[c] = static_cast<int>(std::clamp(gain * kUnity, 1.0, 65536.0));
  }
  const auto minimum = std::min(base[0], base[2]);
  if (normalize && minimum < kUnity) result.common = (1 << 28) / minimum;
  for (int c = 0; c < 3; ++c) {
    const auto scaled = (std::int64_t{base[c]} * result.common) >> 14;
    const int lower = normalize ? kUnity : 1;
    int packed = static_cast<std::uint16_t>(std::clamp<std::int64_t>(scaled, lower, 65536));
    if (packed == kUnity - 1 || packed == kUnity + 1) packed = kUnity;
    result.request[c] = packed;
  }
  return result;
}

inline int sensorPedestal(const float black[4], int white) {
  if (white <= 0) return 0;
  std::array<float, 4> phases{black[0], black[1], black[2], black[3]};
  std::sort(phases.begin(), phases.end());
  return static_cast<int>(std::clamp((phases[1] + phases[2]) * (0.5 * kWhite / white), 0.0,
                                     double(kWhite - 1)));
}

}  // namespace filmkit::digital::m9
