#pragma once

#include "DirDevelopment.h"
#include "FilmExposure.h"
#include "Grain.h"
#include "OutputGamut.h"
#include "PrintScan.h"

#include <cstdint>
#include <memory>
#include <optional>
#include <utility>

namespace filmkit::spektrafilm {

// A calibrated SDR rendering intent: D65 CIELAB or an encoded sRGB D65 LUT.
struct ScanLook {
    std::array<double, 12> hueTurn{};
    std::array<double, 12> logChromaRatio{};
    std::array<double, 9> toneInput{}, toneOutput{};
    std::array<double, 9> toneSlope{};
    std::uint32_t lutSide = 0;
    std::vector<Triplet> lut;  // R slowest, B fastest, then RGB output channels.

    bool prepare();
    double lightness(double input) const;
    Triplet apply(Triplet encodedRgb) const;
};

// Prepared spectral recipe; direct scans omit printing, not film development.
struct NegativeRenderParams {
    EmulsionType filmType = EmulsionType::Negative;
    bool directScan = false;
    bool compensatePrintExposure = false;
    Triplet midgrayRaw{};
    double pixelUm = 0.0;
    std::array<Triplet, 3> xyzFromRgb{};
    std::size_t responseSide = 0;
    std::vector<Triplet> response;
    double exposureEv = 0.0;
    double captureExposureEv = 0.0;  // Scene exposure correction, not a print reference adjustment.
    HighlightBoost boost;
    double lensBlurUm = 0.0;
    FilmHalation halation;
    double exposureCorrection = 1.0;
    std::vector<double> filmAxis;
    std::vector<Triplet> filmStock;
    Triplet filmGamma{1.0, 1.0, 1.0};
    DirCouplers dir;
    std::vector<Triplet> grainTotal;
    std::vector<GrainLayers> grainLayers;
    GrainParams grain;
    SpectralProjection enlarger, scanner;
    double printExposure = 1.0;
    PrintReferences references;
    DensityCurve paperCurve;
    PaperGlare glare;
    double scanLensBlur = 0.0;
    double unsharpSigma = 0.0;
    double unsharpAmount = 0.0;
    std::optional<ScanLook> scanLook;
    bool vulkanReadback = false;  // Shutter-frozen opt-in, not a recipe parameter.

    explicit NegativeRenderParams(DensityCurve curve) : paperCurve(std::move(curve)) {}
};

struct RenderWorkers {
    std::size_t pixels = 4;
    std::size_t grain = 4;
    std::size_t output = 4;
    std::size_t filters = 1;
};

struct RenderTimings {
    double hanatos = 0.0;
    double filmExposure = 0.0;
    double dir = 0.0;
    double grain = 0.0;
    GrainTimings grainParts;
    double paperExposure = 0.0;
    double paperDevelopment = 0.0;
    double scanSpectral = 0.0;
    double scanGlare = 0.0;
    double scanOutput = 0.0;
    ScanOutputTimings scanOutputParts;
    double total = 0.0;
};

// Overwrites scene-linear Rec.2020 with encoded sRGB, without clipping.
// Includes temporary-buffer allocation; no file I/O or reference pixel reads.
// The optional LUT applies only at the two spectral projection stages.
// On failure discard the image. Replay hooks exist only for oracle validation.
bool renderNegativeSrgb(std::vector<Triplet>& image, std::size_t width, std::size_t height,
                         const NegativeRenderParams& params, SpectralBackend backend,
                         RenderWorkers workers, std::uint64_t grainSeed,
                         std::uint64_t glareSeed, RenderTimings* timings = nullptr,
                         const GrainReplay* grainReplay = nullptr,
                         std::span<const double> glareReplay = {}, bool useSpectralLut = false);

// Production overload: image owns exactly count fully written pixels. It may
// adopt the developed buffer, so no full-frame copy or zero fill is needed.
bool renderNegativeSrgb(std::unique_ptr<Triplet[]>& image, std::size_t count,
                        std::size_t width, std::size_t height, const NegativeRenderParams& params,
                        SpectralBackend backend, RenderWorkers workers, std::uint64_t grainSeed,
                        std::uint64_t glareSeed, RenderTimings* timings, bool useSpectralLut);

#if defined(FILMKIT_VULKAN_HANATOS)
// Starts from the full-frame Hanatos exposure, including gain when boost is off.
bool renderNegativeSrgbFromHanatos(std::unique_ptr<Triplet[]>& image, std::size_t count,
                                   std::size_t width, std::size_t height, const NegativeRenderParams& params,
                                   SpectralBackend backend, RenderWorkers workers, std::uint64_t grainSeed,
                                   std::uint64_t glareSeed, RenderTimings* timings, bool useSpectralLut);
#endif

// Independent uniform patches, not a blurred ramp. Only stochastic texture is
// disabled for this display-reference calibration; the photograph is unchanged.
// Returns the selected recipe's full negative/paper/scan linear RGB response.
bool negativeNeutralResponse(const NegativeRenderParams& params, SpectralBackend backend,
                              std::span<Triplet> response, std::size_t workers = 1);

// Versioned engine-private controls, independent of the shared FilmParams ABI.
bool applyRenderOptions(NegativeRenderParams& params, std::span<const double> options);

}  // namespace filmkit::spektrafilm
