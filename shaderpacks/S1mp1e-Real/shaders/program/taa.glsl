// S1mp1e Real — 時間抗鋸齒（TAA）。
// 每一幀的幾何都被偏移了不到一個像素（Halton 序列，8 個位置輪流），所以同一個像素在連續幾幀裡取樣到稍微不同的位置。
// 這個 pass 把這一幀和「上一幀的結果重投影到這一幀」混合：邊緣變平滑、細節穩定、低取樣的雜訊被時間平均掉。
// 為了不殘影，歷史會被夾進這一幀 3x3 鄰域的顏色範圍（YCoCg 空間的方差裁切）；手持物件跟著鏡頭動，不做世界座標重投影。
//   colortex0   這一幀的場景（HDR）
//   colortex11  歷史（上一幀的輸出，跨幀保留）→ 這一幀的輸出

#include "/lib/settings.glsl"
#include "/lib/common.glsl"
#include "/lib/uniforms.glsl"
#include "/lib/buffers.glsl"

#ifdef VERTEX
out vec2 texcoord;
void main() {
    gl_Position = ftransform();
    texcoord = (gl_TextureMatrix[0] * gl_MultiTexCoord0).xy;
}
#endif

#ifdef FRAGMENT
uniform sampler2D colortex0;
uniform sampler2D colortex3;
uniform sampler2D colortex6;
uniform sampler2D colortex11;
uniform sampler2D depthtex0;
in vec2 texcoord;

/* RENDERTARGETS: 11 */
layout(location = 0) out vec4 outHistory;

vec3 toYCoCg(vec3 c) { return vec3(0.25 * c.r + 0.5 * c.g + 0.25 * c.b, 0.5 * c.r - 0.5 * c.b, -0.25 * c.r + 0.5 * c.g - 0.25 * c.b); }
vec3 fromYCoCg(vec3 c) { return vec3(c.x + c.y - c.z, c.x + c.z, c.x - c.y - c.z); }

// 可逆的亮度壓縮（Karis）：在曝光後的空間裡做混合，極亮的小點（太陽、火焰）不會在邊緣閃爍
float exposure;
vec3 compress(vec3 c) { c *= exposure; return c / (1.0 + luminance(c)); }
vec3 expand(vec3 c) { return c / max(1.0 - luminance(c), 1e-4) / exposure; }

// Catmull-Rom 取歷史（5 次雙線性取樣，比單純雙線性銳利，連續幾幀下來不會越來越糊）
vec3 historyCatmullRom(vec2 uv) {
    vec2 size = vec2(viewWidth, viewHeight);
    vec2 pos = uv * size;
    vec2 c = floor(pos - 0.5) + 0.5;
    vec2 f = pos - c;
    vec2 w0 = f * (-0.5 + f * (1.0 - 0.5 * f));
    vec2 w1 = 1.0 + f * f * (-2.5 + 1.5 * f);
    vec2 w2 = f * (0.5 + f * (2.0 - 1.5 * f));
    vec2 w3 = f * f * (-0.5 + 0.5 * f);
    vec2 w12 = w1 + w2;
    vec2 tc0 = (c - 1.0) / size, tc3 = (c + 2.0) / size, tc12 = (c + w2 / w12) / size;
    vec3 r = textureLod(colortex11, vec2(tc12.x, tc0.y), 0.0).rgb * (w12.x * w0.y)
           + textureLod(colortex11, vec2(tc0.x, tc12.y), 0.0).rgb * (w0.x * w12.y)
           + textureLod(colortex11, tc12, 0.0).rgb * (w12.x * w12.y)
           + textureLod(colortex11, vec2(tc3.x, tc12.y), 0.0).rgb * (w3.x * w12.y)
           + textureLod(colortex11, vec2(tc12.x, tc3.y), 0.0).rgb * (w12.x * w3.y);
    float wsum = w12.x * w0.y + w0.x * w12.y + w12.x * w12.y + w3.x * w12.y + w12.x * w3.y;
    return max(r / wsum, vec3(0.0));
}

// 把歷史朝範圍中心拉回範圍內（不是逐軸夾，顏色不會偏）
vec3 clipToBox(vec3 h, vec3 center, vec3 extent) {
    vec3 d = h - center;
    vec3 u = abs(d / max(extent, vec3(1e-5)));
    float m = max(u.x, max(u.y, u.z));
    return m > 1.0 ? center + d / m : h;
}

void main() {
    exposure = max(texelFetch(colortex6, ivec2(0), 0).r, 1e-6);
    ivec2 px = ivec2(gl_FragCoord.xy);
    ivec2 maxPx = ivec2(viewWidth, viewHeight) - 1;
    vec3 cur = texelFetch(colortex0, px, 0).rgb;

    // 3x3 鄰域：顏色的平均與標準差
    vec3 m1 = vec3(0.0), m2 = vec3(0.0);
    for (int y = -1; y <= 1; y++) {
        for (int x = -1; x <= 1; x++) {
            vec3 c = toYCoCg(compress(texelFetch(colortex0, clamp(px + ivec2(x, y), ivec2(0), maxPx), 0).rgb));
            m1 += c; m2 += c * c;
        }
    }
    vec3 mean = m1 / 9.0;
    vec3 sigma = sqrt(max(m2 / 9.0 - mean * mean, vec3(0.0)));
    vec3 curC = toYCoCg(compress(cur));
    // 最近的深度（中心與四個斜角就夠）：重投影用最近的那個點，物體邊緣才不會拖出背景的殘影
    float closest = texelFetch(depthtex0, px, 0).r;
    closest = min(closest, texelFetch(depthtex0, clamp(px + ivec2(-1, -1), ivec2(0), maxPx), 0).r);
    closest = min(closest, texelFetch(depthtex0, clamp(px + ivec2( 1, -1), ivec2(0), maxPx), 0).r);
    closest = min(closest, texelFetch(depthtex0, clamp(px + ivec2(-1,  1), ivec2(0), maxPx), 0).r);
    closest = min(closest, texelFetch(depthtex0, clamp(px + ivec2( 1,  1), ivec2(0), maxPx), 0).r);

    // 重投影：這個點在上一幀的畫面位置
    vec2 prevUv = texcoord;
    // 手持物件（solid.glsl 的 HAND 標記）只會在很近的地方：遠處的像素不必讀標記
    vec3 vpClosest = screenToView(texcoord, closest);
    bool hand = -vpClosest.z < 2.0 && abs(texelFetch(colortex3, px, 0).b - 0.125) < 0.04;
    if (!hand) {
        vec3 p = viewToPlayer(vpClosest);
        if (closest >= 1.0) p = normalize(p) * 1e5;                    // 天空：只有轉動，沒有平移
        vec4 c = gbufferPreviousProjection * (gbufferPreviousModelView * vec4(p + cameraPosition - previousCameraPosition, 1.0));
        prevUv = c.w > 0.0 ? c.xy / c.w * 0.5 + 0.5 : vec2(-1.0);
    }
    bool valid = all(greaterThan(prevUv, vec2(0.0))) && all(lessThan(prevUv, vec2(1.0)));
    if (!valid) { outHistory = vec4(cur, 1.0); return; }

    vec3 hist = toYCoCg(compress(historyCatmullRom(prevUv)));
    hist = clipToBox(hist, mean, sigma * 1.25);
    // 鏡頭動得快時多相信這一幀（模糊比殘影少）；靜止時累積更多幀
    float motionPx = length((prevUv - texcoord) * vec2(viewWidth, viewHeight));
    float alpha = mix(0.1, 0.35, saturate(motionPx / 12.0));
    vec3 res = fromYCoCg(mix(hist, curC, alpha));
    outHistory = vec4(expand(max(res, vec3(0.0))), 1.0);
}
#endif
