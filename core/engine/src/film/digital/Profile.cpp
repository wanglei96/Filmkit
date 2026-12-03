#include "Profile.h"

#include "../spektrafilm/ParallelPixels.h"
#include "../spektrafilm/SpatialFilter.h"

#include <algorithm>
#include <bit>
#include <cmath>
#include <limits>

namespace filmkit::digital {
namespace {

bool cubeSize(std::uint32_t side, std::size_t& count) {
    if (side < 2 || side > std::numeric_limits<std::size_t>::max() / side / side) return false;
    count = static_cast<std::size_t>(side) * side * side;
    return count <= (std::numeric_limits<std::size_t>::max() - 40) / 24;
}

bool validOptions(const Options& options) {
    return std::isfinite(options.sharpRadius) && options.sharpRadius >= 0.0 &&
           std::isfinite(options.sharpAmount) && options.sharpAmount >= 0.0 &&
           std::ranges::all_of(options.workingToCamera, [](double x) { return std::isfinite(x); });
}

double decode(double x) {
    return x <= 0.04045 ? x / 12.92 : std::pow((x + 0.055) / 1.055, 2.4);
}

double encode(double x) {
    x = std::clamp(x, 0.0, 1.0);
    return x <= 0.0031308 ? 12.92 * x : 1.055 * std::pow(x, 1.0 / 2.4) - 0.055;
}

bool exposureGain(const Profile& profile, double ev, double& gain) {
    gain = std::exp2(profile.exposureEv + ev);
    return std::isfinite(ev) && std::isfinite(gain) && gain > 0.0;
}

// PhotonCamera 721d6c7c LeicaToneAlgorithm: 14-bit floor, signed integer
// MAC/high word, two R/G branches and the original uninterpolated byte LUT.
bool firmwareEvaluate(const Profile& p, const Options& options, const Triplet& scene,
                      double gain, Triplet& encoded) {
    if (!options.hasCameraTransform) return false;
    for (double x : scene) if (!std::isfinite(x)) return false;
    std::array<std::int32_t, 3> q{};
    for (int row = 0; row < 3; ++row) {
        double value = 0;
        for (int c = 0; c < 3; ++c) value += options.workingToCamera[row*3+c] * scene[c];
        value *= gain;
        if (!std::isfinite(value)) return false;
        const bool spatial = options.m9Flags & (M9Sharpening | M9HighlightClipping);
        q[row] = static_cast<std::int32_t>(std::floor(spatial
            ? std::clamp(value * m9::kWhite, 0.0, double(m9::kCurveInputMax))
            : std::clamp(value, 0.0, 1.0) * m9::kWhite));
    }
    const int branch = q[0] >= q[1] ? 0 : 9;
    for (int row = 0; row < 3; ++row) {
        std::int64_t sum = 0;
        for (int c = 0; c < 3; ++c) sum += std::int64_t{p.matrices[branch+row*3+c]} * q[c];
        const int index = std::clamp<int>(static_cast<int>(sum >> 16), 0, 2047);
        encoded[row] = p.curve[index] / 255.0;
    }
    return true;
}

// LittleCMS tetrahedral vertex order, matching ScanLook, with B-fastest axis strides.
bool evaluate(const Profile& p, const Triplet& scene, double gain, double denominator,
              Triplet& result) {
    std::array<std::size_t, 3> lower{};
    Triplet fraction{};
    const std::array<std::size_t, 3> stride{std::size_t(p.side) * p.side, p.side, 1};
    std::array<int, 3> order{0, 1, 2};
    for (double x : scene) if (!std::isfinite(x)) return false;
    for (int c = 0; c < 3; ++c) {
        double t;
        if (p.arriLogC4) {
            const auto [a, b, offset, cut, slope] = kLogC4;
            const double x = gain * (kAwg4FromRec2020[3*c] * scene[0] +
                                    kAwg4FromRec2020[3*c+1] * scene[1] +
                                    kAwg4FromRec2020[3*c+2] * scene[2]);
            if (!std::isfinite(x)) return false;
            t = x < cut ? (x - cut) / slope : (std::log2(a*x + 64.0) - 6.0) * b / 14.0 + offset;
        } else {
            const double x = std::clamp(scene[c] * gain, -p.shaperMax, p.shaperMax);
            t = 0.5 + 0.5 * std::copysign(std::log1p(p.shaperScale * std::abs(x)) / denominator, x);
        }
        const double position = std::clamp(t, 0.0, 1.0) * (p.side - 1);
        lower[c] = std::min(static_cast<std::size_t>(position), std::size_t(p.side - 2));
        fraction[c] = position - lower[c];
    }
    // Identical axis comparison to ScanLook; ties have zero barycentric weight.
    std::sort(order.begin(), order.end(), [&](int a, int b) { return fraction[a] > fraction[b]; });
    std::size_t vertex = lower[0] * stride[0] + lower[1] * stride[1] + lower[2];
    const auto a = p.lut[vertex];
    vertex += stride[order[0]];
    const auto b = p.lut[vertex];
    vertex += stride[order[1]];
    const auto c = p.lut[vertex];
    vertex += stride[order[2]];
    const auto d = p.lut[vertex];
    for (int channel = 0; channel < 3; ++channel) {
        result[channel] = std::clamp((1.0 - fraction[order[0]]) * a[channel] +
            (fraction[order[0]] - fraction[order[1]]) * b[channel] +
            (fraction[order[1]] - fraction[order[2]]) * c[channel] + fraction[order[2]] * d[channel], 0.0, 1.0);
        if (p.arriLogC4) result[channel] = std::pow(result[channel], 2.4);
    }
    return true;
}

}  // namespace

bool validate(const Profile& p) {
    if (p.arriLogC4 && (p.firmware || p.side != 65 || p.exposureEv != 0.0)) return false;
    if (p.firmware) {
        double gain = 0;
        if (!exposureGain(p, 0, gain) || p.curve.front() != 0 || p.curve.back() != 255 ||
            !std::is_sorted(p.curve.begin(), p.curve.end())) return false;
        for (int row = 0; row < 6; ++row) {
            std::int64_t magnitude = 0;
            for (int c = 0; c < 3; ++c) magnitude += std::abs(int(p.matrices[row*3+c]));
            if (magnitude * 16383 > std::numeric_limits<std::int32_t>::max()) return false;
        }
        return true;
    }
    std::size_t count = 0;
    double gain = 0.0;
    if (!cubeSize(p.side, count) || p.lut.size() != count ||
        !std::isfinite(p.shaperScale) || p.shaperScale <= 0.0 ||
        !std::isfinite(p.shaperMax) || p.shaperMax <= 0.0 ||
        !std::isfinite(p.shaperScale * p.shaperMax) ||
        !(std::log1p(p.shaperScale * p.shaperMax) > 0.0) ||
        !std::isfinite(p.exposureEv) || !exposureGain(p, 0.0, gain)) return false;
    return std::ranges::all_of(p.lut, [](const Triplet& rgb) {
        return std::ranges::all_of(rgb, [](double x) { return std::isfinite(x) && x >= 0.0 && x <= 1.0; });
    });
}

std::shared_ptr<const Profile> loadProfile(std::span<const std::byte> bytes, std::string* error) {
    if (error) error->clear();
    const auto fail = [&](const char* message) -> std::shared_ptr<const Profile> {
        if (error) *error = message;
        return {};
    };
    if (bytes.size() < 40) return fail("FKD1 header truncated");
    const auto integer = [&](std::size_t offset, std::size_t size) {
        std::uint64_t value = 0;
        for (std::size_t i = 0; i < size; ++i)
            value |= std::uint64_t(std::to_integer<unsigned char>(bytes[offset + i])) << (8 * i);
        return value;
    };
    // <4I d> header; 18 int16 DSP coefficients; 2*(illuminant+9 int16 CM);
    // 2048 original uint8 curve entries. CM is consumed on the Kotlin side.
    if (integer(0, 4) == 0x314d4b46) {
        if ((bytes.size() != 2148 && bytes.size() != 2148 + m9::kAssetSize) || integer(4,4) != 1 || integer(8,4) != 2 || integer(12,4) != 0 ||
            integer(60,2) != 17 || integer(80,2) != 21)
            return fail("invalid FKM1 layout or standard sRGB mode");
        auto p = std::make_shared<Profile>();
        p->firmware = true;
        p->exposureEv = std::bit_cast<double>(integer(16,8));
        for (int i = 0; i < 18; ++i)
            p->matrices[i] = std::bit_cast<std::int16_t>(static_cast<std::uint16_t>(integer(24+2*i,2)));
        for (int i = 0; i < 2048; ++i) p->curve[i] = integer(100+i,1);
        if (bytes.size() > 2148) {
            std::size_t offset = 2148;
            for (auto& mode : p->m9SharpModes) {
                mode = integer(offset++, 1);
                if (mode < 1 || mode > 7) return fail("invalid M9 sharpening mode");
            }
            p->m9SharpTables.resize(m9::kIso.size() * m9::kLutSize);
            for (auto& value : p->m9SharpTables) {
                value = std::bit_cast<std::int16_t>(static_cast<std::uint16_t>(integer(offset, 2)));
                offset += 2;
            }
        }
        if (!validate(*p)) return fail("invalid FKM1 matrix, curve or exposure");
        return p;
    }
    // FKA1 uses the same byte order and 40-byte header as FKD1, but bytes
    // 16..39 are reserved: the LogC4 encoding, white and display EOTF are fixed.
    const bool arri = integer(0, 4) == 0x31414b46;
    if ((!arri && integer(0, 4) != 0x31444b46) || integer(4, 4) != 1 || integer(12, 4) != 0)
        return fail("invalid FKD1/FKA1 magic, version or reserved field");
    const auto side = static_cast<std::uint32_t>(integer(8, 4));
    if (arri && (side != 65 || integer(16, 8) || integer(24, 8) || integer(32, 8)))
        return fail("invalid FKA1 lattice size or reserved bytes");
    std::size_t count = 0;
    if (!cubeSize(side, count) || bytes.size() != 40 + count * 24)
        return fail("invalid FKD1 cube size or payload length");
    auto profile = std::make_shared<Profile>();
    profile->arriLogC4 = arri;
    profile->side = side;
    if (!arri) {
        profile->shaperScale = std::bit_cast<double>(integer(16, 8));
        profile->shaperMax = std::bit_cast<double>(integer(24, 8));
        profile->exposureEv = std::bit_cast<double>(integer(32, 8));
    }
    profile->lut.resize(count);
    std::size_t offset = 40;
    for (auto& rgb : profile->lut) for (auto& value : rgb) {
        value = std::bit_cast<double>(integer(offset, 8));
        offset += 8;
    }
    if (!validate(*profile)) return fail("invalid FKD1 shaper, exposure or RGB value");
    return profile;
}

bool parseOptions(std::span<const double> values, Options& options) {
    if (!((values.size() == 3 && values[0] == 1.0) ||
          (values.size() == 12 && values[0] == 2.0) ||
          (values.size() == 15 && values[0] == 3.0))) return false;
    Options parsed{values[1], values[2]};
    if (values.size() >= 12) {
        parsed.hasCameraTransform = true;
        std::copy_n(values.begin()+3, 9, parsed.workingToCamera.begin());
        const auto& m = parsed.workingToCamera;
        const double det = m[0]*(m[4]*m[8]-m[5]*m[7])-m[1]*(m[3]*m[8]-m[5]*m[6])+m[2]*(m[3]*m[7]-m[4]*m[6]);
        if (!std::isfinite(det) || std::abs(det) < 1e-12) return false;
    }
    if (values.size() == 15) {
        const auto integer = [&](int offset, int minimum, int maximum, int& field) {
            const double number = values[offset];
            if (!std::isfinite(number) || number < minimum || number > maximum || number != std::floor(number))
                return false;
            field = static_cast<int>(number);
            return true;
        };
        if (!integer(12, 1, 15, parsed.m9Flags) ||
            !integer(13, 0, m9::kLevels - 1, parsed.m9SharpeningLevel) ||
            !integer(14, 0, std::numeric_limits<int>::max(), parsed.sensorIso)) return false;
    }
    if (!validOptions(parsed)) return false;
    options = parsed;
    return true;
}

bool sample(const Profile& p, const Triplet& scene, double captureEv, Triplet& encoded) {
    if (p.firmware) return false; // A same-frame camera transform is mandatory.
    double gain = 0.0;
    if (!validate(p) || !exposureGain(p, captureEv, gain) ||
        !evaluate(p, scene, gain, std::log1p(p.shaperScale * p.shaperMax), encoded)) return false;
    for (auto& value : encoded) value = encode(value);
    return true;
}

bool sample(const RenderParams& params, const Triplet& scene, double captureEv, Triplet& encoded) {
    if (!params.profile || !validate(*params.profile) || !validOptions(params.options)) return false;
    if (!params.profile->firmware) return sample(*params.profile, scene, captureEv, encoded);
    double gain = 0;
    return exposureGain(*params.profile, captureEv, gain) &&
        firmwareEvaluate(*params.profile, params.options, scene, gain, encoded);
}

bool sharpenSrgb(std::span<Triplet> image, std::size_t width, std::size_t height,
                 const Options& options, std::size_t workers) {
    using namespace spektrafilm;
    if (!width || !height || width > image.size() / height || image.size() != width * height ||
        !validOptions(options) || !workers || workers > 8) return false;
    const double sigma = options.sharpRadius * (double(std::max(width, height)) / 4000.0);
    if (!std::isfinite(sigma) || sigma > double(std::numeric_limits<int>::max()) / 3.0) return false;
    const bool sharpen = options.sharpAmount > 0.0 && !gaussianBlurIsIdentity(sigma);
    if (!parallelPixels(image.size(), workers, [&](auto begin, auto count) {
        for (std::size_t i = begin; i < begin + count; ++i) for (auto& x : image[i]) {
            if (!std::isfinite(x) || x < 0.0 || x > 1.0) return false;
            if (sharpen) x = decode(x);
        }
        return true;
    })) return false;
    if (!sharpen) return true;
    std::array<std::vector<double>, 3> buffers;
    for (auto& plane : buffers) plane.resize(image.size());
    const std::array<std::span<double>, 3> planes{buffers[0], buffers[1], buffers[2]};
    if (sigma >= 1.0 / 6.0 && sigma < 3.0) {
        if (!unsharpRgbFir(image, planes, width, height, sigma, options.sharpAmount, workers)) return false;
        return parallelPixels(image.size(), workers, [&](auto begin, auto count) {
            for (std::size_t i = begin; i < begin + count; ++i) for (int c = 0; c < 3; ++c) {
                if (!std::isfinite(planes[c][i])) return false;
                image[i][c] = encode(planes[c][i]);
            }
            return true;
        });
    }
    for (int c = 0; c < 3; ++c) {
        for (std::size_t i = 0; i < image.size(); ++i) planes[0][i] = image[i][c];
        if (!gaussianBlur(planes[0], planes[1], planes[2], width, height, sigma, workers)) return false;
        for (std::size_t i = 0; i < image.size(); ++i) {
            const double value = planes[0][i] + options.sharpAmount * (planes[0][i] - planes[1][i]);
            if (!std::isfinite(value)) return false;
            image[i][c] = encode(value);
        }
    }
    return true;
}

bool renderSrgb(std::span<Triplet> image, std::size_t width, std::size_t height,
                const RenderParams& params, double captureEv, std::size_t workers) {
    if (!params.profile || !validate(*params.profile) || !validOptions(params.options) ||
        !width || !height || width > image.size() / height || image.size() != width * height ||
        !workers || workers > 8) return false;
    const auto& p = *params.profile;
    double gain = 0.0;
    if (!exposureGain(p, captureEv, gain)) return false;
    const double denominator = std::log1p(p.shaperScale * p.shaperMax);
    return spektrafilm::parallelPixels(image.size(), workers, [&](auto begin, auto count) {
        for (std::size_t i = begin; i < begin + count; ++i) {
            if (p.firmware) {
                if (!firmwareEvaluate(p, params.options, image[i], gain, image[i])) return false;
                continue;
            }
            if (!evaluate(p, image[i], gain, denominator, image[i])) return false;
            for (auto& value : image[i]) value = encode(value);
        }
        return true;
    }) && sharpenSrgb(image, width, height, params.options, workers);
}

bool neutralResponse(const Profile& p, double captureEv, std::span<Triplet> response,
                     std::size_t workers) {
    if (p.firmware) return false;
    double gain = 0.0;
    if (!validate(p) || response.size() < 2 || !workers || workers > 8 ||
        !exposureGain(p, captureEv, gain)) return false;
    const double denominator = std::log1p(p.shaperScale * p.shaperMax);
    return spektrafilm::parallelPixels(response.size(), workers, [&](auto begin, auto count) {
        for (std::size_t i = begin; i < begin + count; ++i) {
            const double x = double(i) / double(response.size() - 1);
            if (!evaluate(p, {x, x, x}, gain, denominator, response[i])) return false;
        }
        return true;
    });
}

bool neutralResponse(const RenderParams& params, double captureEv, std::span<Triplet> response,
                     std::size_t workers) {
    if (!params.profile || !validate(*params.profile) || !validOptions(params.options)) return false;
    if (!params.profile->firmware) return neutralResponse(*params.profile, captureEv, response, workers);
    if (response.size() < 2 || !workers || workers > 8) return false;
    double gain = 0;
    if (!exposureGain(*params.profile, captureEv, gain)) return false;
    return spektrafilm::parallelPixels(response.size(), workers, [&](auto begin, auto count) {
        for (std::size_t i = begin; i < begin + count; ++i) {
            const double x = double(i) / double(response.size()-1);
            if (!firmwareEvaluate(*params.profile, params.options, {x,x,x}, gain, response[i])) return false;
            for (auto& value : response[i]) value = decode(value);
        }
        return true;
    });
}

}  // namespace filmkit::digital
