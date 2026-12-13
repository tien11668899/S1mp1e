#ifndef MINECRAFT_FOG_GLSL
#define MINECRAFT_FOG_GLSL
// S1mp1e：原版 fog.glsl 的同名、同介面實作（距離霧的數學和原版一樣）。
// S1mp1e Real 渲染器接手時，原版的世界著色器（實體、方塊實體、粒子、文字、外框……）被複製成 HDR 版本並加上
// S1MP1E_HDR：它們的顏色是「已經是螢幕上的樣子」的值，這裡轉成場景的輻射亮度（線性化、除以目前的曝光），
// 經過我們的曝光與 AgX 之後才會和原版看起來一樣亮，而不是一片黑。距離霧交給渲染器的空氣透視，這裡不疊。

layout(std140) uniform Fog {
    vec4 FogColor;
    float FogEnvironmentalStart;
    float FogEnvironmentalEnd;
    float FogRenderDistanceStart;
    float FogRenderDistanceEnd;
    float FogSkyEnd;
    float FogCloudsEnd;
};

float linear_fog_value(float vertexDistance, float fogStart, float fogEnd) {
    if (vertexDistance <= fogStart) return 0.0;
    if (vertexDistance >= fogEnd) return 1.0;
    return (vertexDistance - fogStart) / (fogEnd - fogStart);
}

float total_fog_value(float sphericalVertexDistance, float cylindricalVertexDistance, float environmentalStart, float environmentalEnd,
                      float renderDistanceStart, float renderDistanceEnd) {
    return max(linear_fog_value(sphericalVertexDistance, environmentalStart, environmentalEnd),
               linear_fog_value(cylindricalVertexDistance, renderDistanceStart, renderDistanceEnd));
}

#ifdef S1MP1E_HDR
uniform sampler2D RealExposure;   // S1mp1e Real 的 1x1 曝光（上一幀量的）
#endif

vec4 apply_fog(vec4 inColor, float sphericalVertexDistance, float cylindricalVertexDistance, float environmentalStart, float environmentalEnd,
               float renderDistanceStart, float renderDistanceEnd, vec4 fogColor) {
#ifdef S1MP1E_HDR
#ifdef S1MP1E_WEATHER
    // 雨滴是透明的水：看到的是它折射、反射的天空（灰白、半透明的一道道），不是原版貼圖的藍線。雪的貼圖本來就是白的，不動
    float s1mx = max(inColor.r, max(inColor.g, inColor.b)), s1mn = min(inColor.r, min(inColor.g, inColor.b));
    float s1rain = smoothstep(0.15, 0.35, (s1mx - s1mn) / max(s1mx, 1e-3));
    inColor = mix(inColor, vec4(vec3(0.90, 0.95, 1.0) * (s1mx * 0.80), inColor.a * 0.50), s1rain);
#endif
    float exposure = max(texelFetch(RealExposure, ivec2(0), 0).r, 1e-6);
    vec3 linear = pow(max(inColor.rgb, vec3(0.0)), vec3(2.2));
    return vec4(linear / exposure, inColor.a);
#else
    float fogValue = total_fog_value(sphericalVertexDistance, cylindricalVertexDistance, environmentalStart, environmentalEnd,
                                     renderDistanceStart, renderDistanceEnd);
    return vec4(mix(inColor.rgb, fogColor.rgb, fogValue * fogColor.a), inColor.a);
#endif
}

float fog_spherical_distance(vec3 pos) {
    return length(pos);
}

float fog_cylindrical_distance(vec3 pos) {
    return max(length(pos.xz), abs(pos.y));
}

#endif
