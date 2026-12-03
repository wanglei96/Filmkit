#pragma once

namespace filmkit::digital::m9 {

inline constexpr char kWhiteBalanceGlsl[] = R"(
// uM9Wb.w is the shared pedestal in the virtual 14-bit sensor domain.
// Independent exposure switch in the floating FilmKit WB path.
uniform highp ivec4 uM9Wb;
uniform highp float uM9Exposure;
float m9Wb(float sensorSignal, float oldValue, int channel) {
    if (uM9Wb.w < 0) return oldValue * uM9Exposure;
    highp int pedestal = uM9Wb.w;
    highp int span = 16383 - pedestal;
    // A merged/reconstructed view can legitimately exceed the sensor white.
    // Keep that source value until the operation that owns the upper clamp.
    highp int code = int(floor(clamp(sensorSignal, -1.0, 4.0) * float(span))) + pedestal;
    if (!any(equal(uM9Wb.xyz, ivec3(16384)))) return -float(pedestal) / float(span);
    highp int gain = uM9Wb[channel];
    if (gain != 16384) {
        // Split to keep the signed product in range, including over-white
        // HDR inputs. (delta * gain) >> 14 with arithmetic shift.
        highp int delta = code - pedestal;
        code = clamp(pedestal + (delta >> 14) * gain + (((delta & 16383) * gain) >> 14), 0, 16383);
    }
    return float(code - pedestal) / float(span);
}
)";

}  // namespace filmkit::digital::m9

namespace filmkit::digital::m9 {

// BF561 Process_Sharpness and ASMRedBlueInterpolation1. Use the original
// unsharpened colour difference plane and the sharpened complete green plane.
inline constexpr char kReconstructionGlsl[] = R"(#version 300 es
precision highp float;
precision highp int;
in vec2 vUV0;
layout(location = 0) out vec4 oColor;
uniform highp sampler2D uGreen;
uniform highp sampler2D uMosaic;
uniform highp isampler2D uSharp;
uniform highp sampler2D uLsc;
uniform highp sampler2D uMask;
uniform ivec2 uSize;
uniform int uRed;
uniform int uPedestal;
uniform bool uUseSharp;
uniform bool uClip;
uniform bool uHasMask;
uniform bool uSourceOrder;
int code(float signal) {
    return uPedestal + int(floor(clamp(signal, -1.0, 4.0) * float(16383 - uPedestal)));
}
int greenCode(ivec2 p) {
    return code(texelFetch(uGreen, clamp(p, ivec2(0), uSize - 1), 0).g);
}
int sharpenedGreen(ivec2 p, int g) {
    if (!uUseSharp || any(lessThan(p, ivec2(2))) || any(greaterThanEqual(p, uSize - 2))) return g;
    int sum = 0;
    for (int y = -1; y <= 1; ++y) {
        for (int x = -1; x <= 1; ++x) {
            int sampleCode = clamp(greenCode(p + ivec2(x, y)), 0, 16383);
            sum += sampleCode * (2 - abs(x)) * (2 - abs(y));
        }
    }
    int center = clamp(g, 0, 16383);
    int index = clamp(center - (sum >> 4), -1024, 1024) + 1024;
    int adjustment = texelFetch(uSharp, ivec2(index, 0), 0).r;
    return clamp(center + adjustment, 0, 16383);
}
ivec2 samePhase(ivec2 p) {
    ivec2 phase = p & 1;
    return clamp(p, phase, phase + ((uSize - 1 - phase) & ~1));
}
int colorDifference(ivec2 p, int channel) {
    p = samePhase(p);
    return clamp(code(texelFetch(uMosaic, p, 0)[channel]) - greenCode(p), -32768, 32767);
}
int interpolateDifference(ivec2 p, int phase, int channel) {
    ivec2 offset = (p & 1) ^ ivec2(phase & 1, phase >> 1);
    if (offset.x == 0 && offset.y == 0) return colorDifference(p, channel);
    if (offset.y == 0) {
        ivec2 dx = ivec2(1, 0);
        return (colorDifference(p - dx, channel) + colorDifference(p + dx, channel)) >> 1;
    }
    if (offset.x == 0) {
        ivec2 dy = ivec2(0, 1);
        return (colorDifference(p - dy, channel) + colorDifference(p + dy, channel)) >> 1;
    }
    int upper = (colorDifference(p + ivec2(-1, -1), channel) +
                 colorDifference(p + ivec2( 1, -1), channel)) >> 1;
    int lower = (colorDifference(p + ivec2(-1,  1), channel) +
                 colorDifference(p + ivec2( 1,  1), channel)) >> 1;
    return (upper + lower) >> 1;
}
vec3 lscAt(ivec2 p) {
    ivec2 gridSize = textureSize(uLsc, 0);
    vec2 pos = (vec2(p) + 0.5) / vec2(uSize) * vec2(gridSize) - 0.5;
    ivec2 begin = ivec2(floor(pos));
    ivec2 stop = gridSize - 1;
    vec2 t = fract(pos);
    vec3 upper = mix(texelFetch(uLsc, clamp(begin, ivec2(0), stop), 0).rgb,
                     texelFetch(uLsc, clamp(begin + ivec2(1, 0), ivec2(0), stop), 0).rgb, t.x);
    vec3 lower = mix(texelFetch(uLsc, clamp(begin + ivec2(0, 1), ivec2(0), stop), 0).rgb,
                     texelFetch(uLsc, clamp(begin + ivec2(1, 1), ivec2(0), stop), 0).rgb, t.x);
    return mix(upper, lower, t.y);
}
void main() {
    vec2 uv = vec2(vUV0.x, 1.0 - vUV0.y);
    ivec2 p = uSourceOrder ? ivec2(gl_FragCoord.xy) :
        clamp(ivec2(uv * vec2(uSize)), ivec2(0), uSize - 1);
    int green = sharpenedGreen(p, greenCode(p));
    int red = green + interpolateDifference(p, uRed, 0);
    int blue = green + interpolateDifference(p, uRed ^ 3, 2);
    if (uClip) {
        red = clamp(red, 0, 16383);
        blue = clamp(blue, 0, 16383);
    }
    vec3 signal = (vec3(red, green, blue) - float(uPedestal)) / float(16383 - uPedestal);
    oColor = vec4(signal * lscAt(p), uHasMask ? texelFetch(uMask, p, 0).r : 0.0);
}
)";

}  // namespace filmkit::digital::m9
