#pragma once

namespace filmkit::grain {
inline constexpr char kGrainShaderPreamble[] = R"FKG(#version 300 es
precision highp float;
precision highp int;
layout(location=0) out vec4 oColor;
uniform highp sampler2D uTex;
vec3 decode(vec3 x){return mix(pow(max((x+0.055)/1.055,0.0),vec3(2.4)),x/12.92,lessThanEqual(x,vec3(0.04045)));}
vec3 encode(vec3 x){return mix(1.055*pow(max(x,0.0),vec3(1.0/2.4))-0.055,12.92*x,lessThanEqual(x,vec3(0.0031308)));}
float labf(float x){return x>216.0/24389.0?pow(x,1.0/3.0):(24389.0/27.0*x+16.0)/116.0;}
float ilabf(float x){return x>6.0/29.0?x*x*x:(116.0*x-16.0)*27.0/24389.0;}
vec3 lab(vec3 c){vec3 l=decode(c);vec3 xyz=vec3(dot(l,vec3(.4124564,.3575761,.1804375))/.95047,dot(l,vec3(.2126729,.7151522,.0721750)),dot(l,vec3(.0193339,.1191920,.9503041))/1.08883);vec3 f=vec3(labf(xyz.x),labf(xyz.y),labf(xyz.z));return vec3(116.0*f.y-16.0,500.0*(f.x-f.y),200.0*(f.y-f.z));}
vec3 fromLab(vec3 c){float fy=(c.x+16.0)/116.0;vec3 xyz=vec3(ilabf(fy+c.y/500.0)*.95047,ilabf(fy),ilabf(fy-c.z/200.0)*1.08883);return encode(vec3(dot(xyz,vec3(3.2404542,-1.5371385,-.4985314)),dot(xyz,vec3(-.9692660,1.8760108,.0415560)),dot(xyz,vec3(.0556434,-.2040259,1.0572252))));}
)FKG";

inline constexpr char kGrainParticleShader[] = R"FKG(
uint wang(uint s) {
 s=(s^61u)^(s>>16u);s*=9u;s^=s>>4u;s*=668265261u;s^=s>>15u;return s;
}
uint nextRandom(inout uint s){s^=s<<13u;s^=s>>17u;s^=s<<5u;return s;}
float uniformRandom(inout uint s){return clamp(float(nextRandom(s))/4294967295.0,1.0/4294967295.0,1.0-1.0/16777216.0);}
uniform float uPopulation;
uniform uint uSeed;
void main() {
    ivec2 pixel = ivec2(gl_FragCoord.xy);
    float lightness = clamp(lab(texelFetch(uTex, pixel, 0).rgb).x * .01, 0.0, 1.0);
    float probability = clamp((lightness + .03) / 1.03, 1e-6, 1.0 - 1e-6);
    float saturation = 1.0 - probability * .85 * (1.0 - 1e-6);
    float mean = uPopulation * probability / saturation;
    uint state = wang((uint(pixel.y) * 65537u + uint(pixel.x)) ^ wang(uSeed + 1u));
    float draw = uniformRandom(state);
    // Inverse CDF. The caller bounds the population and hence the Poisson mean.
    float mass = exp(-mean), cdf = mass;
    int count = 0;
    while (draw > cdf && count < 96) {
        ++count;
        mass *= mean / float(count);
        cdf += mass;
    }
    float residual = 1.03 * saturation * (float(count) - mean) / uPopulation;
    oColor = vec4(residual, 0.0, 0.0, 1.0);
}
)FKG";

inline constexpr char kGrainBlendShader[] = R"FKG(
uniform highp sampler2D uDensity;
uniform vec2 uSize;
uniform float uGaussian[3];
uniform float uAmount, uMidtone, uPivot, uOutMax, uZebra;

float particleResidual(ivec2 pixel) {
    ivec2 limit = ivec2(uSize) - 1;
    float residual = 0.0;
    for (int y = -2; y <= 2; ++y) {
        for (int x = -2; x <= 2; ++x) {
            float weight = uGaussian[abs(x)] * uGaussian[abs(y)];
            residual += weight * texelFetch(uDensity, clamp(pixel + ivec2(x,y), ivec2(0), limit), 0).r;
        }
    }
    return residual;
}
float dhash(vec2 p){vec3 q=fract(vec3(p.xyx)*.1031);q+=dot(q,q.yzx+33.33);return fract((q.x+q.y)*q.z);}

void main() {
    vec2 pixel = gl_FragCoord.xy;
    vec3 color = lab(texelFetch(uTex, ivec2(pixel), 0).rgb);
    float lightness = clamp(color.x / 100.0, 0.0, 1.0);
    float peak = pow(max(lightness, 1e-6), 1.0 / (1.0 + 3.0 * uPivot));
    float response = mix(1.0, 4.0 * peak * (1.0 - peak), uMidtone * .01);
    color.x = clamp(color.x + uAmount * response * particleResidual(ivec2(pixel)), 0.0, 100.0);
    vec3 rgb = fromLab(color);
    if (uOutMax >= 0.0) {
        float maximum = uOutMax > 0.0 ? uOutMax : 255.0;
        rgb += (dhash(pixel) + dhash(pixel + vec2(37,17)) - 1.0) / maximum;
    }
    if (uZebra > 0.0 && dot(rgb, vec3(.2126,.7152,.0722)) >= uZebra) {
        float stripe = step(.5, fract((pixel.x - pixel.y) / 12.0));
        rgb = mix(rgb, vec3(stripe), .9);
    }
    oColor = vec4(clamp(rgb, 0.0, 1.0), 1.0);
}
)FKG";
} // namespace filmkit::grain
