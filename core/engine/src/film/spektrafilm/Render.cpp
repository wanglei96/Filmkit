#include "Render.h"
#include "OutputGamut.h"
#include "ParallelPixels.h"
#include "SpectralLut.h"
#include "SpatialWorkspace.h"

#if defined(FILMKIT_VULKAN_HANATOS)
#include "HanatosVulkan.h"
#endif

#include <algorithm>
#include <chrono>
#include <cmath>
#include <memory>
#include <numbers>
#include <optional>

namespace filmkit::spektrafilm {
#if defined(FILMKIT_VULKAN_STILL_PROBE) && defined(__aarch64__)
bool tryVulkanScan(std::span<const Triplet> xyz, int w, int h, Triplet scannerWhiteXyz,
                   double lensBlurSigma, double unsharpSigma, double unsharpAmount, bool useLut);
#endif
namespace {

template <class Exact, class Finish>
bool projectFrame(std::span<Triplet> pixels, const SpectralProjection& projection,
                  SpectralBackend backend, std::size_t workers, bool useSpectralLut,
                  const std::pair<Triplet, Triplet>& bounds, Exact exact, Finish finish) {
    constexpr std::size_t kSpectralLutSide = 49;
    SpectralLut lut;
    const bool ready = useSpectralLut &&
        lut.prepare(projection, backend, bounds.first, bounds.second, kSpectralLutSide, workers);
    return parallelPixels(pixels.size(), workers, [&](auto begin, auto count) {
        const auto part = pixels.subspan(begin, count);
        if (!ready) return exact(part);
        const auto resolve = [&](std::span<Triplet> run, bool fromTable) {
            if (run.empty()) return true;
            if (!fromTable) return exact(run);
            decodeLogSpectralLight(run, backend);
            for (auto& v : run) v = finish(v);
            return true;
        };
        std::size_t start = 0;
        bool fromTable = false;
        for (std::size_t i = 0; i < count; ++i) {
            Triplet logLight;
            const bool found = lut.sample(part[i], logLight);
            if (found != fromTable) {
                if (!resolve(part.subspan(start, i - start), fromTable)) return false;
                start = i;
                fromTable = found;
            }
            if (found) part[i] = logLight;
        }
        return resolve(part.subspan(start), fromTable);
    });
}

template <class Buffer>
bool renderSrgb(Buffer& image, std::size_t size, std::size_t width, std::size_t height,
                const NegativeRenderParams& p, SpectralBackend backend,
                RenderWorkers workers, std::uint64_t grainSeed,
                std::uint64_t glareSeed, RenderTimings* timings,
                const GrainReplay* grainReplay, std::span<const double> glareReplay,
                bool useSpectralLut, bool hanatosPrepared = false) {
    using Clock = std::chrono::steady_clock;
    if (timings) *timings = {};
    const auto view = [&](Buffer& buffer) -> std::span<Triplet> {
        if constexpr (requires { buffer.get(); }) return {buffer.get(), size};
        else return buffer;
    };
    if (!width || !height || width > size / height || width * height != size ||
        !workers.pixels || workers.pixels > 8 || !workers.grain || workers.grain > 8 ||
        !workers.output || workers.output > 8 || !workers.filters || workers.filters > 8 ||
        !hasSpectralBackend(backend)) return false;
    RenderTimings t;
    const auto start = Clock::now();
    std::optional<ScopedPixelWorkers> pool;
    const auto maxWorkers = std::max({workers.pixels, workers.grain, workers.output, workers.filters});
    if (size >= 16384) {
        auto* current = ScopedPixelWorkers::current();
        if (!current || !current->supports(maxWorkers)) pool.emplace(maxWorkers);
    }
    auto previous = start;
    const auto mark = [&](double& field) {
        const auto now = Clock::now();
        field = std::chrono::duration<double>(now - previous).count();
        previous = now;
    };
    const auto pixels = [&] { return view(image); };
    SpatialWorkspace workspace(size);
    auto enlarger = p.enlarger;
    if (!p.directScan && p.compensatePrintExposure) {
        // Match the recipe's unboosted, unblurred midgray reference. Scene
        // exposure correction must not be compensated away by the enlarger.
        std::array<Triplet, 1> reference{{p.midgrayRaw}};
        for (auto& v : reference[0]) v = std::log10(std::fmax(v * std::exp2(p.exposureEv), 0.0) + 1e-10);
        const DensityCurve curve(p.filmAxis, p.filmStock, p.filmGamma);
        auto unit = enlarger;
        unit.gain = {1.0, 1.0, 1.0}; unit.preflash = {};
        if (!curve.develop(reference, reference) ||
            !projectLogSpectral(unit, reference, reference, backend)) return false;
        const double mean = (reference[0][0] + reference[0][1] + reference[0][2]) / 3.0;
        enlarger.gain.fill(std::pow(10.0, -mean));
    }
    const double exposureEv = p.exposureEv + p.captureExposureEv;
    double exposureGain = 1.0;
    if (p.boost.ev == 0.0 && !prepareFilmExposureGain(exposureEv, p.boost, exposureGain)) return false;
    std::size_t projected = hanatosPrepared ? size : 0;
#if defined(FILMKIT_VULKAN_HANATOS)
    if (!hanatosPrepared && size >= 1024 * 1024 && hanatosVulkanMode() == HanatosVulkanMode::CpuInput) {
        const auto result = projectHanatosVulkan(pixels(), p.xyzFromRgb, p.response, p.responseSide,
                                                exposureGain, workers.pixels);
        if (!result) return false;
        projected = *result;
    }
#endif
    if (projected < size && !parallelPixels(size - projected, workers.pixels, [&](auto begin, auto count) {
            const auto part = pixels().subspan(projected + begin, count);
            return projectHanatosRaw(part, part, p.xyzFromRgb, p.response, p.responseSide, exposureGain);
        })) return false;
    mark(t.hanatos);
    if ((p.boost.ev != 0.0 && !boostFilmRaw(pixels(), exposureEv, p.boost)) ||
        !finishFilmLogExposure(pixels(), width, height, p.pixelUm, p.lensBlurUm,
                               p.halation, p.exposureCorrection, workers.filters, &workspace)) return false;
    mark(t.filmExposure);
    const auto makeWork = [size] {
        if constexpr (requires (Buffer b) { b.get(); }) return std::make_unique_for_overwrite<Triplet[]>(size);
        else return Buffer(size);
    };
    // Full-frame DIR writes in place only after generating all inhibitor planes.
    const bool planar = size >= 16384;
    Buffer work;
    if (!planar) work = makeWork();
    if (!developFilmBeforeGrain(pixels(), planar ? pixels() : view(work), width, height, p.pixelUm,
                                p.filmAxis, p.filmStock, p.filmGamma,
                                p.filmType, p.dir, workers.filters, &workspace)) return false;
    if (!planar) image.swap(work);
    mark(t.dir);
    if (p.grain.active) {
        if (planar) work = makeWork();
        // Grain owns its own work planes; do not increase its peak memory use.
        workspace.release();
        if (!applyFilmGrain(pixels(), view(work), width, height, p.pixelUm, p.grainTotal, p.grainLayers,
                            p.filmType, p.grain, grainSeed, grainReplay,
                            &t.grainParts, workers.grain, workers.filters)) return false;
        image.swap(work);
    }
    Buffer{}.swap(work);
    mark(t.grain);
    std::pair<Triplet, Triplet> filmBounds{};
    if (useSpectralLut) {
        for (const auto& knot : p.filmStock) for (int c = 0; c < 3; ++c) {
            filmBounds.first[c] = std::min(filmBounds.first[c], knot[c]);
            filmBounds.second[c] = std::max(filmBounds.second[c], knot[c]);
        }
        for (int c = 0; c < 3; ++c) {
            filmBounds.first[c] = std::min(filmBounds.first[c], -p.grain.densityFloor[c]);
        }
    }
    if (!p.directScan) {
        if (!projectFrame(pixels(), enlarger, backend, workers.pixels, useSpectralLut, filmBounds,
                          [&](auto part) {
                              return exposePaperRaw(enlarger, part, part, p.printExposure, p.references, backend);
                          }, [&](Triplet raw) {
                              for (auto& v : raw) v = v * p.printExposure * p.references.exposureScale;
                              return raw;
                          })) return false;
        mark(t.paperExposure);
        if (!parallelPixels(size, workers.pixels, [&](auto begin, auto count) {
                return developPaper(pixels().subspan(begin, count), p.paperCurve);
            })) return false;
        mark(t.paperDevelopment);
    }
    if (!projectFrame(pixels(), p.scanner, backend, workers.pixels, useSpectralLut,
                      !useSpectralLut || p.directScan ? filmBounds : p.paperCurve.densityBounds(),
                      [&](auto part) {
                          return projectSpectralLight(p.scanner, part, part, backend);
                      }, [](Triplet xyz) { return xyz; })) return false;
    mark(t.scanSpectral);
    if (!finishPaperScanXYZ(p.scanner, pixels(), width, height, p.references, p.glare,
                            glareSeed, glareReplay, workers.filters, workers.pixels, &workspace)) return false;
    mark(t.scanGlare);
    Triplet white{};
    for (const auto& band : p.scanner.bands) {
        for (std::size_t c = 0; c < 3; ++c) white[c] += band.illuminant * band.response[c];
    }
    for (auto& value : white) value /= p.scanner.normalizer;
#if defined(FILMKIT_VULKAN_STILL_PROBE) && defined(__aarch64__)
    // The experimental GPU scan can pack the base directly, before the recipe look.
    if (p.scanLook || !tryVulkanScan(pixels(), static_cast<int>(width), static_cast<int>(height), white,
                       p.scanLensBlur, p.unsharpSigma, p.unsharpAmount, !p.grain.active))
#endif
    {
        // Scan filtering overwrites all used work planes, so no clearing pass is needed.
        if (!finishScanSrgb(pixels(), width, height, white, p.scanLensBlur, p.unsharpSigma,
                            p.unsharpAmount, true, workspace.plane(0), workspace.plane(1),
                            workspace.plane(2), workers.output, workers.filters,
                            timings ? &t.scanOutputParts : nullptr,
                            !p.grain.active)) return false;
    }
    if (p.scanLook && !parallelPixels(size, workers.output, [&](auto begin, auto count) {
            for (auto& rgb : pixels().subspan(begin, count)) rgb = p.scanLook->apply(rgb);
            return true;
        })) return false;
    mark(t.scanOutput);
    pool.reset();
    t.total = std::chrono::duration<double>(Clock::now() - start).count();
    if (timings) *timings = t;
    return true;
}

}  // namespace

bool ScanLook::prepare() {
    if (lutSide || !lut.empty()) {
        if (lutSide < 2 || lutSide > 65 ||
            lut.size() != std::size_t(lutSide) * lutSide * lutSide) return false;
        return std::all_of(lut.begin(), lut.end(), [](const auto& rgb) {
            return std::all_of(rgb.begin(), rgb.end(), [](double c) {
                return std::isfinite(c) && c >= 0.0 && c <= 1.0;
            });
        });
    }
    if (toneInput.front() != 0.0 || toneInput.back() != 100.0 ||
        toneOutput.front() != 0.0 || toneOutput.back() != 100.0) return false;
    std::array<double, 8> step, secant;
    for (std::size_t i = 0; i < step.size(); ++i) {
        step[i] = toneInput[i + 1] - toneInput[i];
        if (step[i] < 1.0 || toneOutput[i + 1] <= toneOutput[i]) return false;
        secant[i] = (toneOutput[i + 1] - toneOutput[i]) / step[i];
    }
    for (std::size_t i = 0; i < hueTurn.size(); ++i) {
        if (std::abs(hueTurn[i]) > 180.0 || std::abs(logChromaRatio[i]) > 4.0) return false;
    }
    // Monotone PCHIP derivatives for increasing tone knots.
    const auto endpoint = [](double h0, double h1, double d0, double d1) {
        return std::max(0.0, ((2.0 * h0 + h1) * d0 - h0 * d1) / (h0 + h1));
    };
    toneSlope.front() = endpoint(step[0], step[1], secant[0], secant[1]);
    toneSlope.back() = endpoint(step[7], step[6], secant[7], secant[6]);
    for (std::size_t i = 1; i + 1 < toneSlope.size(); ++i) {
        const double w1 = 2.0 * step[i] + step[i - 1];
        const double w2 = step[i] + 2.0 * step[i - 1];
        toneSlope[i] = (w1 + w2) / (w1 / secant[i - 1] + w2 / secant[i]);
    }
    return true;
}

double ScanLook::lightness(double input) const {
    if (input <= 0.0 || input >= 100.0) return std::clamp(input, 0.0, 100.0);
    const auto i = std::upper_bound(toneInput.begin(), toneInput.end(), input) - toneInput.begin() - 1;
    const double step = toneInput[i + 1] - toneInput[i];
    const double t = (input - toneInput[i]) / step, u = 1.0 - t;
    return u * u * ((1.0 + 2.0 * t) * toneOutput[i] + t * step * toneSlope[i]) +
           t * t * ((1.0 + 2.0 * u) * toneOutput[i + 1] - u * step * toneSlope[i + 1]);
}

Triplet ScanLook::apply(Triplet rgb) const {
    if (!lut.empty()) {
        std::array<double, 3> fraction;
        std::array<std::size_t, 3> stride{std::size_t(lutSide) * lutSide, lutSide, 1};
        std::size_t index = 0;
        for (std::size_t c = 0; c < 3; ++c) {
            const double position = (std::isnan(rgb[c]) ? 0.0 : std::clamp(rgb[c], 0.0, 1.0)) * (lutSide - 1);
            const auto lower = static_cast<std::size_t>(position);
            fraction[c] = position - lower;
            index += lower * stride[c];
            if (lower == lutSide - 1) stride[c] = 0;
        }
        std::array<std::size_t, 3> order{0, 1, 2};
        std::sort(order.begin(), order.end(), [&](auto a, auto b) { return fraction[a] > fraction[b]; });
        const auto a = order[0], b = order[1], c = order[2];
        // Four-vertex barycentric form of LittleCMS TetrahedralInterpFloat's six cases.
        const auto& v0 = lut[index];
        const auto& v1 = lut[index += stride[a]];
        const auto& v2 = lut[index += stride[b]];
        const auto& v3 = lut[index + stride[c]];
        Triplet out;
        for (std::size_t channel = 0; channel < 3; ++channel) {
            out[channel] = (1.0 - fraction[a]) * v0[channel] +
                           (fraction[a] - fraction[b]) * v1[channel] +
                           (fraction[b] - fraction[c]) * v2[channel] + fraction[c] * v3[channel];
        }
        return out;
    }
    constexpr double delta = 6.0 / 29.0;
    constexpr double radians = std::numbers::pi / 180.0;
    const auto unit = [](double x) { return std::clamp(x, 0.0, 1.0); };
    for (auto& c : rgb) {
        c = unit(c);
        c = c <= 0.04045 ? c / 12.92 : std::pow((c + 0.055) / 1.055, 2.4);
    }
    const auto labF = [](double c) {
        return c > delta * delta * delta ? std::cbrt(c) : c / (3.0 * delta * delta) + 4.0 / 29.0;
    };
    const auto [r, g, b] = rgb;
    const double x = labF((0.412453 * r + 0.357580 * g + 0.180423 * b) / 0.95047);
    const double y = labF(0.212671 * r + 0.715160 * g + 0.072169 * b);
    const double z = labF((0.019334 * r + 0.119193 * g + 0.950227 * b) / 1.08883);
    const double L = 116.0 * y - 16.0;
    const double a = 500.0 * (x - y), bb = 200.0 * (y - z);
    const double chroma = std::hypot(a, bb);
    const double support = unit((chroma - 2.0) / 10.0) * unit((L - 3.0) / 10.0) * unit((100.0 - L) / 10.0);
    double outA = a, outB = bb;
    if (support > 0.0) {
        static const auto centers = [] {
            std::array<std::array<double, 2>, 12> xy;
            for (std::size_t i = 0; i < xy.size(); ++i) {
                const double angle = i * 30.0 * radians;
                xy[i] = {std::cos(angle), std::sin(angle)};
            }
            return xy;
        }();
        double sum = 0.0, turn = 0.0, ratio = 0.0;
        const double ca = a / chroma, cb = bb / chroma;
        for (std::size_t i = 0; i < centers.size(); ++i) {
            const double weight = std::exp(8.0 * (ca * centers[i][0] + cb * centers[i][1] - 1.0));
            sum += weight;
            turn += weight * hueTurn[i];
            ratio += weight * logChromaRatio[i];
        }
        const double rotation = support / sum * turn * radians;
        const double scale = std::exp(support / sum * ratio);
        outA = scale * (a * std::cos(rotation) - bb * std::sin(rotation));
        outB = scale * (a * std::sin(rotation) + bb * std::cos(rotation));
    }
    const double fy = (lightness(L) + 16.0) / 116.0;
    const auto labInverse = [](double c) {
        return c > delta ? c * c * c : 3.0 * delta * delta * (c - 4.0 / 29.0);
    };
    const double Y = labInverse(fy);
    const auto linearRgb = [&](double chromaScale) -> Triplet {
        const double X = 0.95047 * labInverse(fy + outA * chromaScale / 500.0);
        const double Z = 1.08883 * labInverse(fy - outB * chromaScale / 200.0);
        return {3.2404542 * X - 1.5371385 * Y - 0.4985314 * Z,
               -0.9692660 * X + 1.8760108 * Y + 0.0415560 * Z,
                0.0556434 * X - 0.2040259 * Y + 1.0572252 * Z};
    };
    const auto inGamut = [](Triplet v) {
        return std::all_of(v.begin(), v.end(), [](double c) { return c >= -1e-7 && c <= 1.0 + 1e-7; });
    };
    auto out = linearRgb(1.0);
    if (!inGamut(out)) {
        double lo = 0.0, hi = 1.0;
        for (int i = 0; i < 18; ++i) {
            const double mid = (lo + hi) * 0.5;
            if (inGamut(linearRgb(mid))) lo = mid;
            else hi = mid;
        }
        out = linearRgb(lo);
    }
    for (auto& c : out) {
        c = unit(c);
        c = c <= 0.0031308 ? 12.92 * c : 1.055 * std::pow(c, 1.0 / 2.4) - 0.055;
    }
    return out;
}

bool renderNegativeSrgb(std::vector<Triplet>& image, std::size_t width, std::size_t height,
                        const NegativeRenderParams& p, SpectralBackend backend, RenderWorkers workers,
                        std::uint64_t grainSeed, std::uint64_t glareSeed, RenderTimings* timings,
                        const GrainReplay* grainReplay, std::span<const double> glareReplay,
                        bool useSpectralLut) {
    return renderSrgb(image, image.size(), width, height, p, backend, workers, grainSeed, glareSeed,
                      timings, grainReplay, glareReplay, useSpectralLut);
}

bool renderNegativeSrgb(std::unique_ptr<Triplet[]>& image, std::size_t size,
                        std::size_t width, std::size_t height, const NegativeRenderParams& p,
                        SpectralBackend backend, RenderWorkers workers, std::uint64_t grainSeed,
                        std::uint64_t glareSeed, RenderTimings* timings, bool useSpectralLut) {
    return image && renderSrgb(image, size, width, height, p, backend, workers, grainSeed, glareSeed,
                               timings, nullptr, {}, useSpectralLut);
}

#if defined(FILMKIT_VULKAN_HANATOS)
bool renderNegativeSrgbFromHanatos(std::unique_ptr<Triplet[]>& image, std::size_t size,
                                   std::size_t width, std::size_t height, const NegativeRenderParams& p,
                                   SpectralBackend backend, RenderWorkers workers, std::uint64_t grainSeed,
                                   std::uint64_t glareSeed, RenderTimings* timings, bool useSpectralLut) {
    return image && renderSrgb(image, size, width, height, p, backend, workers, grainSeed, glareSeed,
                               timings, nullptr, {}, useSpectralLut, true);
}
#endif

bool negativeNeutralResponse(const NegativeRenderParams& params, SpectralBackend backend,
                              std::span<Triplet> response, std::size_t workers) {
    if (response.size() < 2) return false;
    auto calibration = params;
    calibration.grain.active = false;
    calibration.glare.roughness = 0.0;
    return parallelPixels(response.size(), workers, [&](auto begin, auto count) {
        std::vector<Triplet> patch(1);
        for (std::size_t i = begin; i < begin + count; ++i) {
            const double x = static_cast<double>(i) / (response.size() - 1);
            patch[0] = {x, x, x};
            if (!renderNegativeSrgb(patch, 1, 1, calibration, backend, {1, 1, 1, 1}, 0, 0)) return false;
            for (std::size_t c = 0; c < 3; ++c) {
                const double v = patch[0][c];
                response[i][c] = v <= 0.04045 ? v / 12.92 : std::pow((v + 0.055) / 1.055, 2.4);
                if (!std::isfinite(response[i][c])) return false;
            }
        }
        return true;
    }, 16);
}

bool applyRenderOptions(NegativeRenderParams& p, std::span<const double> v) {
    // v1: version, grain, area scale, grain blur, halation, scatter, DIR,
    // print EV, scanner blur, unsharp radius, unsharp amount, film size mm.
    if (v.size() != 12 || v[0] != 1.0 ||
        !std::all_of(v.begin(), v.end(), [](double x) { return std::isfinite(x); }) ||
        (v[1] != 0.0 && v[1] != 1.0) || v[2] < 0.1 || v[2] > 4.0 ||
        v[3] < 0.0 || v[3] > 3.0 || v[4] < 0.0 || v[4] > 3.0 ||
        v[5] < 0.0 || v[5] > 3.0 || v[6] < 0.0 || v[6] > 2.0 ||
        v[7] < -3.0 || v[7] > 3.0 || v[8] < 0.0 || v[8] > 3.0 ||
        v[9] < 0.0 || v[9] > 3.0 || v[10] < 0.0 || v[10] > 2.0 ||
        v[11] < 10.0 || v[11] > 100.0) return false;
    p.grain.active = v[1] != 0.0;
    p.grain.particleAreaUm2 *= v[2]; p.grain.finalBlurPx = v[3];
    p.halation.halationAmount *= v[4]; p.halation.scatterAmount *= v[5];
    for (auto& row : p.dir.inhibition) for (auto& x : row) x *= v[6];
    p.printExposure *= std::exp2(v[7]);
    p.scanLensBlur = v[8]; p.unsharpSigma = v[9]; p.unsharpAmount = v[10];
    p.pixelUm = v[11] * 1000.0;
    return true;
}

}  // namespace filmkit::spektrafilm
