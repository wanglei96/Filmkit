// Host regression: g++-14 -std=c++20 -O2 -ffp-contract=off -pthread \
// core/engine/tests/DigitalProfileTest.cpp core/engine/src/film/digital/Profile.cpp \
// core/engine/src/film/spektrafilm/SpatialFilter.cpp -o /tmp/digital-profile-test
#include "../src/film/digital/Profile.h"
#include "../src/film/spektrafilm/SpatialFilter.h"

#include <algorithm>
#include <bit>
#include <cmath>
#include <fstream>
#include <iostream>
#include <limits>
#include <random>
#include <stdexcept>
#include <filesystem>

using namespace filmkit::digital;

namespace {

void check(bool ok, const char* message) {
    if (!ok) throw std::runtime_error(message);
}

void near(double actual, double expected, double tolerance = 2e-13) {
    check(std::abs(actual - expected) <= tolerance, "numeric mismatch");
}

double decode(double value) {
    return value <= 0.04045 ? value / 12.92 : std::pow((value + 0.055) / 1.055, 2.4);
}

double encode(double value) {
    value = std::clamp(value, 0.0, 1.0);
    return value <= 0.0031308 ? value * 12.92 : 1.055 * std::pow(value, 1.0 / 2.4) - 0.055;
}

std::vector<std::byte> binary(const Profile& profile) {
    std::vector<std::byte> bytes;
    const auto append = [&](std::uint64_t value, int count) {
        for (int i = 0; i < count; ++i) bytes.push_back(std::byte((value >> (8 * i)) & 255));
    };
    append(0x31444b46, 4);
    append(1, 4);
    append(profile.side, 4);
    append(0, 4);
    for (double value : {profile.shaperScale, profile.shaperMax, profile.exposureEv})
        append(std::bit_cast<std::uint64_t>(value), 8);
    for (const auto& rgb : profile.lut)
        for (double value : rgb) append(std::bit_cast<std::uint64_t>(value), 8);
    return bytes;
}

// Explicit six-case reference, independently selecting the tetrahedron.
// FKD1 nodes and interpolation remain display-linear until the final OETF.
Triplet oracle(const Profile& profile, Triplet input, double ev, bool linear = false) {
    Triplet fraction{};
    std::array<std::size_t, 3> lower{};
    const std::array<std::size_t, 3> strides{
        std::size_t(profile.side) * profile.side, profile.side, 1};
    for (int channel = 0; channel < 3; ++channel) {
        const double value = std::clamp(input[channel] * std::exp2(profile.exposureEv + ev),
                                       -profile.shaperMax, profile.shaperMax);
        const double position = (0.5 + 0.5 * std::copysign(
            std::log1p(profile.shaperScale * std::abs(value)) /
                std::log1p(profile.shaperScale * profile.shaperMax), value)) * (profile.side - 1);
        lower[channel] = std::min(std::size_t(position), std::size_t(profile.side - 2));
        fraction[channel] = position - lower[channel];
    }
    std::array<int, 3> axes;
    if (fraction[0] >= fraction[1]) {
        if (fraction[1] >= fraction[2]) axes = {0, 1, 2};
        else if (fraction[0] >= fraction[2]) axes = {0, 2, 1};
        else axes = {2, 0, 1};
    } else {
        if (fraction[0] >= fraction[2]) axes = {1, 0, 2};
        else if (fraction[1] >= fraction[2]) axes = {1, 2, 0};
        else axes = {2, 1, 0};
    }
    std::size_t index = lower[0] * strides[0] + lower[1] * strides[1] + lower[2];
    const Triplet a = profile.lut[index];
    const Triplet b = profile.lut[index += strides[axes[0]]];
    const Triplet c = profile.lut[index += strides[axes[1]]];
    const Triplet d = profile.lut[index + strides[axes[2]]];
    Triplet result;
    for (int channel = 0; channel < 3; ++channel) {
        result[channel] = (1 - fraction[axes[0]]) * a[channel] +
            (fraction[axes[0]] - fraction[axes[1]]) * b[channel] +
            (fraction[axes[1]] - fraction[axes[2]]) * c[channel] + fraction[axes[2]] * d[channel];
        if (!linear) result[channel] = encode(result[channel]);
    }
    return result;
}

void numeric(const std::shared_ptr<const Profile>& profile) {
    std::mt19937_64 random(0x464b4431);
    std::uniform_real_distribution<double> distribution(-20, 20);
    std::vector<Triplet> input(4096);
    for (auto& rgb : input) for (auto& value : rgb) value = distribution(random);
    const double maximum = std::numeric_limits<double>::max();
    input[0] = {-16, -1, -1e-12};
    input[1] = {0, 0, 0};
    input[2] = {1, 2, 16};
    input[3] = {maximum, -maximum, 1e-30};
    input[4] = {-0.0, 0.0, -0.0};
    for (double ev : {0.0, -2.0, 2.0}) {
        auto actual = input;
        check(renderSrgb(actual, 64, 64, {profile, {0, 0}}, ev, 4), "render failed");
        for (std::size_t i = 0; i < actual.size(); ++i) {
            const auto expected = oracle(*profile, input[i], ev);
            for (int channel = 0; channel < 3; ++channel) near(actual[i][channel], expected[channel]);
        }
    }
    auto shifted = std::make_shared<Profile>(*profile);
    shifted->exposureEv += 1.25;
    auto expectedExposure = input;
    auto actualExposure = input;
    check(renderSrgb(expectedExposure, 64, 64, {profile, {0, 0}}, 0, 4), "base exposure failed");
    check(renderSrgb(actualExposure, 64, 64, {shifted, {0, 0}}, -1.25, 4), "combined exposure failed");
    check(actualExposure == expectedExposure, "profile/capture exposure applied more than once");

    std::vector<Triplet> neutral(1024), frame(1024);
    for (std::size_t i = 0; i < frame.size(); ++i) frame[i].fill(double(i) / (frame.size() - 1));
    check(neutralResponse(*profile, 0, neutral, 4), "neutral failed");
    check(renderSrgb(frame, 1024, 1, {profile, {0, 0}}, 0, 4), "neutral frame failed");
    for (std::size_t i = 0; i < frame.size(); ++i) {
        const double value = double(i) / double(frame.size() - 1);
        const auto expectedLinear = oracle(*profile, {value, value, value}, 0, true);
        for (int channel = 0; channel < 3; ++channel) {
            near(neutral[i][channel], expectedLinear[channel], 1e-15);
            near(neutral[i][channel], decode(frame[i][channel]), 2e-15);
        }
    }
    Triplet output;
    check(!sample(*profile, {NAN, 0, 0}, 0, output), "accepted NaN input");
    check(!sample(*profile, {INFINITY, 0, 0}, 0, output), "accepted infinite input");
    check(!sample(*profile, {0, 0, 0}, INFINITY, output), "accepted infinite EV");
    check(!sample(*profile, {0, 0, 0}, -2000, output), "accepted underflow EV");
}

void filters() {
    constexpr std::size_t width = 40, height = 31;
    const std::vector<Triplet> image(width * height, {0.4, 0.2, 0.8});
    for (double sigma : {0.0, 0.15, 0.7, 2.99, 3.0, 6.0}) {
        const Options options{sigma * 4000 / width, 0.35};
        auto actual = image;
        check(sharpenSrgb(actual, width, height, options, 4), "constant sharpen failed");
        for (const auto& rgb : actual)
            for (int channel = 0; channel < 3; ++channel) near(rgb[channel], image[0][channel], 3e-12);
        auto impulse = image;
        impulse[width * 15 + 20] = {0.9, 0.8, 0.1};
        actual = impulse;
        check(sharpenSrgb(actual, width, height, options, 4), "impulse sharpen failed");
        std::vector<double> plane(image.size()), blurred(image.size()), scratch(image.size());
        for (int channel = 0; channel < 3; ++channel) {
            for (std::size_t i = 0; i < plane.size(); ++i) plane[i] = decode(impulse[i][channel]);
            check(filmkit::spektrafilm::gaussianBlur(plane, blurred, scratch, width, height, sigma, 1),
                  "reference blur failed");
            for (std::size_t i = 0; i < plane.size(); ++i)
                near(actual[i][channel], encode(plane[i] + 0.35 * (plane[i] - blurred[i])), 4e-12);
        }
    }
    auto invalid = image;
    check(!sharpenSrgb(invalid, width, height, {-1, 0.35}), "accepted negative radius");
    check(!sharpenSrgb(invalid, width, height, {0.7, INFINITY}), "accepted infinite amount");
    check(!sharpenSrgb(invalid, width + 1, height, {}), "accepted wrong dimensions");
}

void grayExposure(const std::shared_ptr<const Profile>& profile) {
    std::vector<Triplet> ramp(1025);
    for (std::size_t i = 0; i < ramp.size(); ++i) {
        const double ev = -16.0 + 32.0 * double(i) / double(ramp.size() - 1);
        ramp[i].fill(0.18 * std::exp2(ev));
    }
    const auto input = ramp;
    check(renderSrgb(ramp, ramp.size(), 1, {profile, {0, 0}}, 0, 4), "gray exposure render failed");
    double previousLuminance = -1;
    for (std::size_t i = 0; i < ramp.size(); ++i) {
        const auto expected = oracle(*profile, input[i], 0, true);
        Triplet linear{};
        for (int channel = 0; channel < 3; ++channel) {
            linear[channel] = decode(ramp[i][channel]);
            near(linear[channel], expected[channel], 2e-15);
        }
        const double luminance = 0.2126 * linear[0] + 0.7152 * linear[1] + 0.0722 * linear[2];
        check(luminance + 1e-12 >= previousLuminance, "gray exposure luminance reversal");
        previousLuminance = luminance;
    }
}

void arriOracle(const std::filesystem::path& dir) {
    std::ifstream file(dir / "arri-logc4-sdr-local.fkd", std::ios::binary);
    const std::vector<char> bytes(std::istreambuf_iterator<char>(file), {});
    std::string error;
    const auto raw = std::as_bytes(std::span(bytes));
    const auto asset = loadProfile(raw, &error);
    check(bool(asset), error.c_str());
    check(asset->arriLogC4 && !asset->firmware && asset->side == 65, "FKA1 layout mismatch");
    auto invalid = std::vector<std::byte>(raw.begin(), raw.end());
    invalid[16] = std::byte{1};
    check(!loadProfile(invalid), "accepted FKA1 with reserved bytes set");
    const auto read = [&](const char* name) {
        std::ifstream input(dir / name, std::ios::binary | std::ios::ate);
        const auto size = input.tellg();
        check(size > 0 && size % sizeof(Triplet) == 0, "invalid oracle fixture size");
        std::vector<Triplet> points(size / sizeof(Triplet));
        input.seekg(0);
        check(bool(input.read(reinterpret_cast<char*>(points.data()), size)), "oracle fixture read failed");
        return points;
    };
    const auto scene = read("native-scene.rgb64");
    for (auto [ev, name] : {std::pair{-2, "native-ref--2.rgb64"},
                             std::pair{0, "native-ref-0.rgb64"},
                             std::pair{2, "native-ref-2.rgb64"}}) {
        auto actual = scene;
        const auto expected = read(name);
        check(actual.size() == expected.size(), "oracle fixture mismatch");
        check(renderSrgb(actual, actual.size(), 1, {asset, {0, 0}}, ev, 4), "FKA1 render failed");
        double worst = 0;
        for (std::size_t i = 0; i < actual.size(); ++i)
            for (int c = 0; c < 3; ++c)
                worst = std::max(worst, std::abs(actual[i][c] - expected[i][c]));
        check(worst < 1e-10, "FKA1 differs from the independent oracle");
        std::cout << "PASS FKA1 original LUT / independent oracle, samples=" << actual.size()
                  << " EV=" << ev << " max=" << worst << '\n';
    }
    std::array<Triplet, 1024> neutral{};
    check(neutralResponse(*asset, 0.0, neutral, 4), "FKA1 neutral response failed");
    std::vector<Triplet> gray(neutral.size());
    for (std::size_t i = 0; i < gray.size(); ++i) gray[i].fill(double(i) / (gray.size() - 1));
    check(renderSrgb(gray, gray.size(), 1, {asset, {0, 0}}, 0.0, 4), "FKA1 neutral render failed");
    for (std::size_t i = 0; i < gray.size(); ++i)
        for (int c = 0; c < 3; ++c) near(encode(neutral[i][c]), gray[i][c], 1e-12);
}

}  // namespace

int main(int argc, char** argv) {
    try {
        Profile profile;
        profile.side = 5;
        for (int red = 0; red < 5; ++red)
            for (int green = 0; green < 5; ++green)
                for (int blue = 0; blue < 5; ++blue)
                    profile.lut.push_back({red / 4.0, green / 4.0, blue / 4.0});
        const auto original = binary(profile);
        std::string error;
        const auto loaded = loadProfile(original, &error);
        check(bool(loaded), "valid binary failed");
        numeric(loaded);
        grayExposure(loaded);
        for (std::size_t size : std::array<std::size_t, 4>{0, 39, 40, original.size() - 1})
            check(!loadProfile(std::span(original).first(size)), "accepted truncated bytes");
        for (int offset : {0, 4, 8, 12}) {
            auto bytes = original;
            bytes[offset] = std::byte{0xff};
            check(!loadProfile(bytes), "accepted invalid header");
        }
        auto extra = original;
        extra.push_back(std::byte{0});
        check(!loadProfile(extra), "accepted trailing bytes");
        for (double value : std::array<double, 4>{NAN, INFINITY, -0.1, 1.1}) {
            profile.lut[0][0] = value;
            check(!loadProfile(binary(profile)), "accepted invalid RGB");
        }
        profile = *loaded;
        for (double value : std::array<double, 5>{0, -1, INFINITY, NAN, 1e308}) {
            profile.shaperScale = value;
            check(!validate(profile), "accepted invalid scale");
        }
        profile = *loaded;
        profile.exposureEv = INFINITY;
        check(!validate(profile), "accepted infinite profile EV");
        Options options;
        check(parseOptions(std::array{1.0, 0.7, 0.35}, options), "options failed");
        check(!parseOptions(std::array{2.0, 0.7, 0.35}, options), "accepted option version");
        check(!parseOptions(std::array<double, 3>{1, NAN, 0.35}, options), "accepted option NaN");
        filters();
        if (argc > 1) {
            std::ifstream file(argv[1], std::ios::binary);
            const std::vector<char> bytes(std::istreambuf_iterator<char>(file), {});
            const auto asset = loadProfile(std::as_bytes(std::span(bytes)), &error);
            check(bool(asset), error.c_str());
            check(asset->side == 65 && asset->shaperScale == 64 && asset->shaperMax == 16 &&
                  asset->exposureEv == 0, "asset contract mismatch");
            numeric(asset);
            grayExposure(asset);
            std::cout << "PASS production FKD1 linear nodes, side65, zero exposure, signed boundary/4096 random samples\n";
        }
        if (argc > 2) arriOracle(argv[2]);
        std::cout << "PASS gray exposure monotonicity -16..16 EV and exact linear neutral reference\n"
                  << "PASS FKD1 invalid headers/length/finite, all tetrahedra, exposure, spatial FIR/recursive parity\n";
    } catch (const std::exception& error) {
        std::cerr << error.what() << '\n';
        return 1;
    }
}
