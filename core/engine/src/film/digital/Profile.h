#pragma once

#include "M9Native.h"

#include <array>
#include <cstddef>
#include <cstdint>
#include <memory>
#include <span>
#include <string>
#include <vector>

namespace filmkit::digital {

using Triplet = std::array<double, 3>;

// FKD1 v1: little-endian <4I3d>, followed by side^3 RGB float64 entries.
// Scene-linear Rec.2020 enters the signed shaper. LUT nodes are display-linear
// sRGB in [0,1]. The renderer applies the sRGB OETF after interpolation.
// R is the slowest axis, B the fastest axis.
struct Profile {
    // FKM1 retains the firmware integer matrices and byte curve verbatim.
    bool firmware = false;
    // FKA1 uses the original ARRI LogC4 lattice with Gamma 2.4 Rec.709 nodes.
    bool arriLogC4 = false;
    std::array<std::int16_t, 18> matrices{};
    std::array<std::uint8_t, 2048> curve{};
    std::uint32_t side = 0;
    double shaperScale = 64.0;
    double shaperMax = 16.0;
    double exposureEv = 0.0;
    std::vector<Triplet> lut;
    std::array<std::uint8_t, m9::kIso.size() * m9::kLevels> m9SharpModes{};
    std::vector<std::int16_t> m9SharpTables;
};

enum M9Feature : int {
    M9Sharpening = 1,
    M9WhiteBalance = 2,
    M9ExposureNormalization = 4,
    M9HighlightClipping = 8,
};

struct Options {
    double sharpRadius = 0.7;  // Gaussian sigma at a reference long edge of 4000 px.
    double sharpAmount = 0.35;
    bool hasCameraTransform = false;
    std::array<double, 9> workingToCamera{1,0,0,0,1,0,0,0,1};
    int m9Flags = 0;
    int m9SharpeningLevel = 2;
    int sensorIso = 0;
};

struct RenderParams {
    std::shared_ptr<const Profile> profile;
    Options options;
};

bool validate(const Profile& profile);
// Row order shared by the CPU transform and the viewfinder uniform.
inline constexpr std::array<double, 9> kAwg4FromRec2020{
    0.8954749659507939, 0.043614558934638475, 0.060910475114567715,
    0.04450566197390885, 0.8545670679827729, 0.10092727004331788,
    0.0, 0.025777047203878783, 0.9742229527961214
};
// ARRI LogC4 Specification §4.1.1 (a, b, c, t, s), derived in the oracle tool.
inline constexpr std::array<double, 5> kLogC4{
    2231.8263090676883, 928.0 / 1023.0, 95.0 / 1023.0,
    -0.01805699611991131, 0.1135972086105891
};
std::shared_ptr<const Profile> loadProfile(std::span<const std::byte> bytes,
                                         std::string* error = nullptr);
bool parseOptions(std::span<const double> values, Options& options);
bool sample(const Profile& profile, const Triplet& scene, double captureEv, Triplet& encoded);
bool sample(const RenderParams& params, const Triplet& scene, double captureEv, Triplet& encoded);
bool sharpenSrgb(std::span<Triplet> encoded, std::size_t width, std::size_t height,
                 const Options& options, std::size_t workers = 1);
bool renderSrgb(std::span<Triplet> scene, std::size_t width, std::size_t height,
                const RenderParams& params, double captureEv, std::size_t workers = 1);
// Samples scene-neutral [0,1] with the same exposure and configured colour stage.
// Result directly retains display-linear sRGB for the existing HDR gainmap solver.
bool neutralResponse(const Profile& profile, double captureEv,
                     std::span<Triplet> response, std::size_t workers = 1);
bool neutralResponse(const RenderParams& params, double captureEv,
                     std::span<Triplet> response, std::size_t workers = 1);

}  // namespace filmkit::digital
