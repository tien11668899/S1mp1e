// S1mp1e Real — 陰影：扭曲的陰影貼圖、依光源角大小的接觸硬化軟陰影（PCSS）、染色玻璃透光、水下的吸收與焦散，
// 以及反射陰影圖（RSM）的一次反彈。要先 include water.glsl。

uniform sampler2D shadowtex0;           // 含半透明（玻璃、水面）的深度
uniform sampler2DShadow shadowtex1;     // 只有不透明物的深度（硬體比較）
uniform sampler2D shadowcolor0;         // 從光源看到的表面顏色
uniform sampler2D shadowcolor1;         // 半透明層：rgb 透光色，a = 0 表示水面

// 玩家附近的陰影像素多、邊緣少；z 壓縮以容納高大的遮擋物
const float SHADOW_DISTORT = 0.85;
float shadowDistortFactor(vec2 p) { return length(p) * SHADOW_DISTORT + (1.0 - SHADOW_DISTORT); }
vec3 distortShadow(vec3 p) { return vec3(p.xy / shadowDistortFactor(p.xy), p.z * 0.2); }

// 開 TAA 時取樣圖樣每個像素、每一幀隨機旋轉，雜訊交給 TAA 平均：少量取樣就有平滑的半影
#ifdef TAA
#if SHADOW_FILTER == 1
const int SHADOW_TAPS = 3;
#elif SHADOW_FILTER == 2
const int SHADOW_TAPS = 5;
#else
const int SHADOW_TAPS = 8;
#endif
#else
#if SHADOW_FILTER == 1
const int SHADOW_TAPS = 4;
#elif SHADOW_FILTER == 2
const int SHADOW_TAPS = 8;
#else
const int SHADOW_TAPS = 12;
#endif
#endif
#ifdef END
const float LIGHT_ANGULAR_RADIUS = 0.07;   // 吸積盤是一大片面光源：影子很柔
const float PENUMBRA_MAX = 22.0;
#else
const float LIGHT_ANGULAR_RADIUS = SUN_ANGULAR_RADIUS;
const float PENUMBRA_MAX = 9.0;
#endif

#ifdef FRAGMENT
// 每個像素、每一幀不同的旋轉角（交錯梯度雜訊加上黃金比例的時間位移）；不開 TAA 時固定不轉
float shadowRotation() {
#ifdef TAA
    return fract(ign(gl_FragCoord.xy) + float(frameCounter % 64) * 0.61803399) * TAU;
#else
    return 0.0;
#endif
}
#endif

// 陰影深度差 → 方塊數（扭曲時 z 乘了 0.2；正交投影的比例取自矩陣）
float shadowDepthToBlocks() { return 2.0 / 0.2 / abs(shadowProjection[2][2]); }

// 頂點用：沿法線偏移約一個半陰影像素後的「未扭曲」陰影裁切座標，以及與玩家的距離。
// 陰影投影是正交的，座標對位置是線性的，所以在頂點算、插值到片段完全正確；只有扭曲留給片段。
vec4 shadowPrepare(vec3 playerPos, vec3 offsetNormal, bool foliage) {
    float dist = length(playerPos);
    vec3 sc = (shadowProjection * vec4((shadowModelView * vec4(playerPos, 1.0)).xyz, 1.0)).xyz;
    float worldTexel = 2.0 * shadowDistance / float(shadowMapResolution) * shadowDistortFactor(sc.xy);
    vec3 biased = playerPos + offsetNormal * (worldTexel * (foliage ? 0.6 : 1.6) + 0.004 * dist);
    return vec4((shadowProjection * vec4((shadowModelView * vec4(biased, 1.0)).xyz, 1.0)).xyz, dist);
}

// 片段用：直接光的可見度（rgb）。1 = 照得到；染色玻璃後面帶玻璃的顏色，水下帶水的吸收與焦散。
// 沒有任何遮擋物的像素（陽光下的大部分畫面）只花四次取樣就結束。
// rot：取樣圖樣的旋轉（弧度）；開 TAA 時由呼叫端給每個像素、每一幀不同的值（shadowRotation()）
vec3 shadowLight(vec4 sv, vec3 worldPos, float rot) {
#ifdef PROF_NO_SHADOW_LOOKUP   // 只在效能剖析版
    return vec3(1.0);
#endif
    float dist = sv.w;
    if (dist > shadowDistance) return vec3(1.0);
    vec3 sp = distortShadow(sv.xyz) * 0.5 + 0.5;
    if (any(lessThan(sp.xy, vec2(0.0))) || any(greaterThan(sp.xy, vec2(1.0)))) return vec3(1.0);
    float zr = sp.z - 0.00008;
    float texel = 1.0 / float(shadowMapResolution);

    mat2 R = mat2(cos(rot), sin(rot), -sin(rot), cos(rot));
    // 找遮擋物：接收點和光源之間那些東西的平均深度
    float blocker = 0.0, hits = 0.0;
    for (int i = 0; i < 4; i++) {
        float d = textureLod(shadowtex0, sp.xy + R * vogelDisk(i, 4) * texel * 5.0, 0.0).r;
        if (d < zr) { blocker += d; hits += 1.0; }
    }
    if (hits < 0.5) return vec3(1.0);
    blocker /= hits;
    float worldTexel = 2.0 * shadowDistance / float(shadowMapResolution) * shadowDistortFactor(sv.xy);
    float penumbra = (zr - blocker) * shadowDepthToBlocks() * 2.0 * LIGHT_ANGULAR_RADIUS;
    float radius = clamp(penumbra / worldTexel, 0.75, PENUMBRA_MAX) * texel;

    float lit = 0.0;
    for (int i = 0; i < SHADOW_TAPS; i++) lit += texture(shadowtex1, vec3(sp.xy + R * vogelDisk(i, SHADOW_TAPS) * radius, zr));
    vec3 vis = vec3(lit / float(SHADOW_TAPS));
#ifdef COLORED_SHADOWS
    if (vis.r > 0.002) {
        // 光路上最前面的半透明層
        float d0 = textureLod(shadowtex0, sp.xy, 0.0).r;
        if (d0 < zr) {
            vec4 layer = textureLod(shadowcolor1, sp.xy, 0.0);
            if (layer.a < 0.5) {
                // 水面：光在水裡走過的距離被吸收（紅光先消失），波浪的聚焦在水底畫出焦散
                float path = (zr - d0) * shadowDepthToBlocks();
                vis *= exp(-WATER_EXT * path) * waterCaustics(worldPos.xz, path, frameTimeCounter);
            } else {
                vis *= layer.rgb;   // 染色玻璃
            }
        }
    }
#endif
    // 接近陰影距離邊緣時淡出，不留一條硬線
    return mix(vis, vec3(1.0), smoothstep(shadowDistance * 0.8, shadowDistance, dist));
}

// 一次反彈（反射陰影圖，Dachsbacher 2005）：陰影貼圖裡的每個像素都是一小片被光照亮的表面，當成小面光源，
// 加總它們照到 playerPos 這個點（法線 n）的光。在頂點算；每個取樣用縮小層取一塊區域的平均位置與顏色。
// 回傳的值再乘上方向光的照度就是反彈來的照度。
vec3 bounceLight(vec3 playerPos, vec3 n, vec3 l) {
    const float R = 7.0;   // 取樣半徑（格，在垂直光線的平面上）
    vec3 c = (shadowProjection * vec4((shadowModelView * vec4(playerPos + n * 0.3, 1.0)).xyz, 1.0)).xyz;
    float clipPerBlock = shadowProjection[0][0];
    float sampleSize = R * 1.77 / sqrt(float(GI_SAMPLES));   // 每個取樣代表的區域邊長（格）
    vec3 sum = vec3(0.0);
    for (int i = 0; i < GI_SAMPLES; i++) {
        vec2 sxy = c.xy + vogelDisk(i, GI_SAMPLES) * R * clipPerBlock;
        float f = shadowDistortFactor(sxy);
        vec2 uv = sxy / f * 0.5 + 0.5;
        if (any(lessThan(uv, vec2(0.0))) || any(greaterThan(uv, vec2(1.0)))) continue;
        // 這塊區域在陰影貼圖裡有幾個像素寬 → 取對應的縮小層
        float lod = max(log2(sampleSize * float(shadowMapResolution) / (2.0 * shadowDistance * f)) - 1.0, 0.0);
        float d = textureLod(shadowtex0, uv, lod).r;
        vec3 albedo = textureLod(shadowcolor0, uv, lod).rgb;
        vec3 ps = (shadowModelViewInverse * vec4((shadowProjectionInverse * vec4(sxy, (d * 2.0 - 1.0) / 0.2, 1.0)).xyz, 1.0)).xyz;
        vec3 v = ps - playerPos;
        float d2 = dot(v, v);
        vec3 dir = v * inversesqrt(d2 + 1e-4);
        // 接收面的餘弦 × 發光面的餘弦（發光面朝著光源，取它對接收方向的投影）／距離平方
        float w = max(dot(n, dir), 0.0) * max(dot(l, -dir) * 0.6 + 0.4, 0.0) / max(d2, 2.0);
        sum += albedo * albedo * w;   // 顏色以平方根存放
    }
    return sum * (R * R / float(GI_SAMPLES));   // π R² / N 的面積權重 × 1/π（朗伯）
}
