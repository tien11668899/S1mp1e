// S1mp1e Real — 光照：方向光（太陽、月亮、末地的吸積盤）、天空光、方塊光、閃電、反彈光，前向著色時每個片段算一次。
// 光的數值是本光影的物理單位（大氣頂端的太陽 = 100），表面回傳出射輻射亮度。

// 火把等方塊光：火焰是點光源——遊戲的光照等級代表離光源幾格（每格降一級），平方反比給出那裡的光；
// 再加一點線性項讓光的邊緣看得清楚，等級 0 時剛好歸零
vec3 blockLight(float blockLm) {
    float l = saturate(blockLm);
    float d = 15.0 * (1.0 - l);
    float k = 12.0 * max(1.0 / ((d + 1.0) * (d + 1.0)) - 1.0 / 256.0, 0.0) + 0.15 * l * l;
    return BLOCKLIGHT_COLOR * k;
}

// 閃電：一條從地面到雲的放電通道，瞬間把周圍照亮（平方反比，加上被雲和空氣散射回來的光）
vec3 lightningLight(vec3 playerPos, vec3 n) {
    if (lightningBoltPosition.w < 0.5) return vec3(0.0);
    vec3 lp = lightningBoltPosition.xyz;
    lp.y = clamp(playerPos.y, lp.y, lp.y + 160.0);   // 通道上離這個點最近的位置
    vec3 d = lp - playerPos;
    float d2 = dot(d, d);
    float nl = max(dot(n, d * inversesqrt(d2 + 1e-3)), 0.0) * 0.8 + 0.2;
    return vec3(0.72, 0.80, 1.0) * (8.0e3 / (d2 + 400.0)) * nl;
}

#if defined NETHER
// 地獄：沒有天空也沒有方向光，只有熔岩照亮的霧
vec3 dimensionAmbient() { return srgbToLinear(fogColor) * 1.2 + vec3(0.02, 0.012, 0.008); }
#elif defined END
// 末地：吸積盤是唯一的大光源（暖白），其餘是星雲的冷光
const vec3 END_LIGHT = vec3(1.0, 0.80, 0.56) * 2.6;
vec3 directLightColor() { return END_LIGHT; }
vec3 skyAmbient(vec3 n, float skyLm) { return vec3(0.050, 0.044, 0.085) * (0.75 + 0.25 * n.y); }
vec3 skyReflection(vec3 r) { return vec3(0.012, 0.010, 0.022); }
#else
// 照到表面的天空光：頭頂的天穹（依光照圖的天空可見度）＋ 地面反彈上來的光
vec3 skyAmbient(vec3 n, float skyLm) {
    float vis = pow(skyLm, 2.6);
    vec3 up = skyIrradianceUp();
    vec3 ground = (up * 0.18 + sunLightAtViewer() * 0.05) * 0.5;
    return vis * (up * (0.5 + 0.5 * n.y) + ground * (0.5 - 0.5 * n.y));
}
#endif

#ifndef NETHER
// 一個表面受方向光、天空光、反彈光、方塊光與閃電照亮。albedo 為線性；n / v / l 為世界空間，v 指向眼睛。
//   direct：方向光的照度 × 可見度（陰影、染色玻璃、水、雲影都已乘進去）
//   bounce：反彈光的照度（色彩溢出）
//   skyRefl：反射方向的天空輻射亮度（光滑表面才用得到）
vec3 shadeSurface(vec3 albedo, vec3 n, vec3 v, vec3 l, vec3 direct, vec3 bounce, vec3 skyRefl, vec2 lm, float ao,
                  float smoothness, float f0, bool foliage, vec3 playerPos) {
    float NdotL = dot(n, l);
    float NdotV = clamp(dot(n, v), 0.001, 1.0);
    float nl = saturate(NdotL);
    // 超出陰影貼圖的距離後，改用天空光照等級分辨室外與洞穴
    float far01 = smoothstep(shadowDistance * 0.8, shadowDistance, length(playerPos));
    direct *= mix(1.0, smoothstep(0.55, 0.92, lm.y), far01);

    vec3 diffuse = direct * nl;
    if (foliage) diffuse += direct * saturate(-NdotL) * 0.32;   // 薄葉片透光
    vec3 color = albedo / PI * (diffuse + (skyAmbient(n, lm.y) + bounce) * ao
                                + blockLight(lm.x) * mix(1.0, ao, 0.7) + lightningLight(playerPos, n));
    if (smoothness > 0.02) {
        // 鏡面：光源的高光（GGX）加上天空的反射；菲涅耳讓掠射角的反射變強
        float alpha = max(sqr(1.0 - smoothness), 0.002);
        vec3 h = normalize(v + l);
        float F = fresnelSchlick(saturate(dot(v, h)), f0);
        color *= 1.0 - F * smoothness;
        color += direct * (F * ggxDV(saturate(dot(n, h)), NdotV, max(nl, 0.001), alpha) * nl);
        color += skyRefl * (fresnelSchlick(NdotV, f0) * smoothness * smoothness * pow(lm.y, 2.6));
    }
    return color;
}
#endif
