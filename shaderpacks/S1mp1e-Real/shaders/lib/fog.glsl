// S1mp1e Real — 空氣裡的介質：
//   空氣（Rayleigh）與懸浮微粒（霧霾）：一直都在，遠方的陸地因此泛藍變淡；被陽光照到的微粒向前散射，
//     被樹、山、建築擋住的地方沒有，於是陽光的方向出現一道道光束（地景散射）
//   地面霧：貼著地面、隨高度變稀的水氣。清晨凝結、下雨時瀰漫，濕的生態域更濃
// 近處（FOG_RANGE 以內）沿視線步進、每一步查陰影貼圖和雲影；更遠的用閉式解接下去。要先 include shadowing.glsl、clouds.glsl。

const float FOG_HEIGHT = 28.0;    // 地面霧的密度每升高這麼多格降到 1/e
const float FOG_RANGE = 224.0;    // 步進的最遠距離

// 懸浮微粒的消光係數（每格）：晴天能見度約 15 公里；濕的生態域與雨天更濃，又乾又熱的地方帶塵土
float airHaze() {
    float hum = humidity();
    float dust = saturate(temperature() - 1.0) * (1.0 - hum);
    return (0.00024 + 0.00022 * hum + 0.00035 * dust + rainStrength * 0.0012) * FOG_DENSITY * LAND_SCATTERING;
}
// 空氣（Rayleigh）加懸浮微粒的消光，三個波長；塵土讓藍光多散掉一點，遠方偏黃
vec3 airExtinction() {
    float dust = saturate(temperature() - 1.0) * (1.0 - humidity());
    return vec3(airHaze()) * mix(vec3(1.0), vec3(0.85, 1.0, 1.35), dust) + RAYLEIGH_SCATTER * 0.0015;
}

// 地面霧在海平面處的消光係數（每格）
float groundFog() {
    float t = float(worldTime % 24000);
    // 遊戲刻 0 = 早上六點：日出前兩小時到日出後兩個多小時有晨霧
    float dawn = saturate(smoothstep(21500.0, 23500.0, t) + (1.0 - smoothstep(600.0, 2900.0, t)) * step(t, 3000.0));
    float h = humidity();
    return (0.0045 * dawn * (0.25 + h) + 0.0055 * rainStrength + 0.0008 * h * h) * FOG_DENSITY;
}
float fogDensityAt(float worldY, float base) { return base * exp(-max(worldY - 62.0, 0.0) / FOG_HEIGHT); }

// 從高度 y0 朝 dirY 方向走 dist 格，穿過的地面霧的光學深度（指數高度霧的閉式解）
float fogOpticalDepth(float y0, float dirY, float dist, float base) {
    float k = max(dirY * dist / FOG_HEIGHT, -30.0);
    float f = abs(k) > 1e-3 ? (1.0 - exp(-k)) / k : 1.0;
    return fogDensityAt(y0, base) * dist * f;
}

#if !defined NETHER && !defined END
// 沿視線步進近處的空氣與地面霧。l / lightCol：方向光；ambientUp：天空照度（已乘上眼睛處的天空可見度）。
// 回傳 rgb = 散射進視線的光，a = 不透明度
vec4 marchFog(vec3 dirW, float maxDist, float dither, vec3 l, vec3 lightCol, vec3 ambientUp) {
    float base = groundFog();
    float haze = airHaze();
    float range = min(maxDist, FOG_RANGE);
    float dt = range / float(FOG_STEPS);
    float cosT = dot(dirW, l);
    // 相位：水滴與微粒強烈向前散射（朝光源看最亮），空氣分子是 Rayleigh
    float phaseFog = mix(phaseHG(cosT, 0.72), 1.0 / (4.0 * PI), 0.35);
    float phaseHaze = mix(phaseHG(cosT, 0.76), 1.0 / (4.0 * PI), 0.2);
    vec3 ray = RAYLEIGH_SCATTER * 0.0015;
    float phaseRay = 3.0 / (16.0 * PI) * (1.0 + cosT * cosT);
    vec3 amb = ambientUp / (4.0 * PI);
    vec3 scat = vec3(0.0);
    float T = 1.0;
    for (int i = 0; i < FOG_STEPS; i++) {
        vec3 p = dirW * ((float(i) + dither) * dt);
        float fog = fogDensityAt(p.y + cameraPosition.y, base);
        // 這一點照不照得到方向光：陰影貼圖（陰影距離邊緣淡出成照得到），再乘上雲影
        vec3 sc = (shadowProjection * vec4((shadowModelView * vec4(p, 1.0)).xyz, 1.0)).xyz;
        vec3 sp = distortShadow(sc) * 0.5 + 0.5;
        float vis = (all(greaterThan(sp.xy, vec2(0.0))) && all(lessThan(sp.xy, vec2(1.0)))) ? texture(shadowtex1, vec3(sp.xy, sp.z)) : 1.0;
        vis = mix(vis, 1.0, smoothstep(shadowDistance * 0.75, shadowDistance * 0.95, length(p)));
        vis *= cloudShadow(p + cameraPosition, l);
        vec3 sigmaS = vec3(fog + haze) + ray;
        vec3 Ls = lightCol * vis * (vec3(fog * phaseFog + haze * phaseHaze) + ray * phaseRay) + amb * sigmaS;
        float ext = fog + haze + ray.g;
        float Ts = exp(-ext * dt);
        scat += Ls / max(ext, 1e-7) * (T * (1.0 - Ts));   // 能量守恆的步進
        T *= Ts;
    }
    return vec4(scat, 1.0 - T);
}
#endif
