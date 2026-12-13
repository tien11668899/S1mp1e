// S1mp1e Real — 地面的雲影：這一點的方向光被雲擋掉多少（1 = 沒被擋）。查 cloud_shadow.fsh 每幀算好的雲影圖：
// 沿著光線投到雲層中間高度 → p.xz − p.y·K + D（K、D 由 Java 算好，見 frame.glsl 的 rf_cloudSh0），換成雲影圖的座標，
// 一次雙線性取樣。在雲層之上的點（高山）不受影響。強度 0（太陽太低、下雨、沒有雲影圖）時不讀。
#ifndef REAL_CLOUD_SHADOW_GLSL
#define REAL_CLOUD_SHADOW_GLSL

#if !defined NETHER && !defined END
uniform sampler2D RealCloudShadow;

float cloudShadowAt(vec3 playerPos) {
#ifdef AB_NOCLOUDSH   // 效能 A/B
    return 1.0;
#endif
    if (rf_cloudSh1.w <= 0.0 || playerPos.y + cameraPosition.y > rf_cloudSh1.z) return 1.0;
    vec2 q = (playerPos.xz - playerPos.y * rf_cloudSh0.xy + rf_cloudSh0.zw) * (0.5 / 1024.0) + 0.5;
    return textureLod(RealCloudShadow, q, 0.0).r;
}
// 同上，遠的地方也有（±1024 格外換遠的那張，±8192 格的邊緣淡出）：遠景地形、遠方的海面、畫面光照緩衝用
float cloudShadowFar(vec3 playerPos) {
#ifdef AB_NOCLOUDSH
    return 1.0;
#endif
    if (rf_cloudSh1.w <= 0.0 || playerPos.y + cameraPosition.y > rf_cloudSh1.z) return 1.0;
    vec2 o = playerPos.xz - playerPos.y * rf_cloudSh0.xy;
    vec2 q = (o + rf_cloudSh0.zw) * (0.5 / 1024.0), e = abs(q);
    float w = smoothstep(0.40, 0.49, max(e.x, e.y)), s = 1.0;
    if (w < 1.0) s = textureLod(RealCloudShadow, q + 0.5, 0.0).r;
    if (w > 0.0) {
        vec2 qf = (o + rf_cloudSh2.xy) * (0.5 / 8192.0), ef = abs(qf);
        s = mix(s, mix(textureLod(RealCloudShadow, qf + 0.5, 0.0).g, 1.0, smoothstep(0.42, 0.50, max(ef.x, ef.y))), w);
    }
    return s;
}
#else
float cloudShadowAt(vec3 playerPos) { return 1.0; }
float cloudShadowFar(vec3 playerPos) { return 1.0; }
#endif

#endif
