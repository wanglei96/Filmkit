#pragma once

namespace filmkit::digital {

// Shared by the RAW viewfinder and the device precision regression.
inline constexpr char kLookupGlsl[] = R"(
uniform bool uFirmware;
uniform bool uM9Spatial;
uniform highp sampler2D uFirmwareCurve;
uniform mat3 uWorkingToCamera;
uniform highp ivec3 uFirmwareA[3];
uniform highp ivec3 uFirmwareB[3];
uniform bool uArriLogC4;
uniform mat3 uAwg4FromRec2020;
uniform vec3 uLogC4; // a, b/14, c
uniform vec2 uLogC4Toe; // cut, slope
vec3 digitalFirmware(vec3 scene) {
    vec3 exposed = (uWorkingToCamera * scene) * uExposure;
    highp ivec3 q = ivec3(floor((uM9Spatial ? clamp(exposed * 16383.0, 0.0, 65535.0)
                                               : clamp(exposed, 0.0, 1.0) * 16383.0)));
    vec3 result;
    for (int row = 0; row < 3; ++row) {
        highp ivec3 m = q.r >= q.g ? uFirmwareA[row] : uFirmwareB[row];
        highp int index = clamp((m.r*q.r + m.g*q.g + m.b*q.b) >> 16, 0, 2047);
        result[row] = texelFetch(uFirmwareCurve, ivec2(index % 1024, index / 1024), 0).r / 255.0;
    }
    return result;
}
vec3 digitalEncodeSrgb(vec3 linear) {
    bvec3 low = lessThanEqual(linear, vec3(0.0031308));
    return mix(1.055 * pow(linear, vec3(1.0 / 2.4)) - 0.055, 12.92 * linear, low);
}
vec3 digitalLookup(vec3 scene) {
    if (uFirmware) return digitalFirmware(scene);
    vec3 shaped;
    if (uArriLogC4) {
        vec3 x = (uAwg4FromRec2020 * scene) * uExposure;
        vec3 cut = vec3(uLogC4Toe.x);
        shaped = mix((log2(uLogC4.x * max(x, cut) + 64.0) - 6.0) * uLogC4.y + uLogC4.z,
                     (x - cut) / uLogC4Toe.y, lessThan(x, cut));
    } else {
        vec3 x = clamp(scene * uExposure, vec3(-uShaper.z), vec3(uShaper.z));
        shaped = 0.5 + 0.5 * sign(x) * log2(1.0 + uShaper.x * abs(x)) * uShaper.y;
    }
    int side = textureSize(uRecipe, 0).x;
    vec3 pos = clamp(shaped, 0.0, 1.0) * float(side - 1);
    ivec3 lower = min(ivec3(floor(pos)), ivec3(side - 2));
    vec3 f = pos - vec3(lower);
    ivec3 order = ivec3(0, 1, 2);
    int swapAxis;
    if (f[order.y] > f[order.x]) { swapAxis = order.x; order.x = order.y; order.y = swapAxis; }
    if (f[order.z] > f[order.y]) { swapAxis = order.y; order.y = order.z; order.z = swapAxis; }
    if (f[order.y] > f[order.x]) { swapAxis = order.x; order.x = order.y; order.y = swapAxis; }
    // GL x is fastest; FKD1 stores B fastest, hence .zyx on every fetch.
    ivec3 vertex = lower;
    vec3 a = texelFetch(uRecipe, vertex.zyx, 0).rgb;
    vertex[order.x] += 1;
    vec3 b = texelFetch(uRecipe, vertex.zyx, 0).rgb;
    vertex[order.y] += 1;
    vec3 c = texelFetch(uRecipe, vertex.zyx, 0).rgb;
    vertex[order.z] += 1;
    vec3 d = texelFetch(uRecipe, vertex.zyx, 0).rgb;
    vec3 display = clamp((1.0 - f[order.x]) * a + (f[order.x] - f[order.y]) * b +
                        (f[order.y] - f[order.z]) * c + f[order.z] * d, 0.0, 1.0);
    return digitalEncodeSrgb(uArriLogC4 ? pow(display, vec3(2.4)) : display);
}
)";

}  // namespace filmkit::digital
