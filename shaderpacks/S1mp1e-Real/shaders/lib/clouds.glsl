// S1mp1e Real — 體積雲：積雲層的密度場、雲內的光（Beer-Lambert 衰減、前向散射、多次散射近似）、落在地面的雲影。
// 密度由一張 2D 覆蓋圖（哪裡有雲）乘上高度剖面，再用 3D 噪聲侵蝕出雲的形狀與邊緣的細節。

uniform sampler3D noise3d;   // R：Perlin-Worley（形狀），G：Worley 碎形（細節）
uniform sampler2D noise2d;

const float CLOUD_BOTTOM = 280.0;   // 雲底與雲頂的世界高度
const float CLOUD_TOP = 680.0;
const float CIRRUS_ALT = 6000.0;   // 卷雲的高度
const float CLOUD_SIGMA = 0.045;    // 密度 1 時每格的消光係數（水滴幾乎只散射不吸收）

// 雲量：晴天零星的積雲，濕的生態域多一些，下雨時佈滿天空
float cloudCover() { return mix(mix(0.30, 0.52, humidity()), 0.96, rainStrength); }
vec2 cloudWind() { return vec2(1.6, 0.5) * frameTimeCounter; }

// 雲的形狀（不含邊緣細節）：給雲內的光線步進和地面雲影用
float cloudShape(vec3 p, float cover) {
    float h = (p.y - CLOUD_BOTTOM) / (CLOUD_TOP - CLOUD_BOTTOM);
    if (h <= 0.0 || h >= 1.0) return 0.0;
    vec2 xz = p.xz + cloudWind();
    float cov = textureLod(noise2d, xz / 5200.0, 0.0).r * 0.65 + textureLod(noise2d, xz / 1700.0 + 0.3, 0.0).g * 0.35;
    // 覆蓋值超過門檻的地方有雲；超過越多，雲長得越高（小雲矮、大雲高聳），雲底是平的
    float need = mix(0.58, 0.30, smoothstep(0.2, 1.0, cover));
    float top = remap(cov, need, need + 0.25, 0.12, 1.0);
    float d = remap(cov, need, need + 0.10, 0.0, 1.0) * saturate(h * 14.0) * saturate((top - h) * 5.0);
    if (d <= 0.0) return 0.0;
    float shape = textureLod(noise3d, vec3(xz.x, p.y * 1.3, xz.y) / 420.0, 0.0).r;
    return remap(d, (1.0 - shape) * 0.45, 1.0, 0.0, 1.0);
}
// 完整密度：形狀再被高頻細節從邊緣侵蝕
float cloudDensity(vec3 p, float cover) {
    float d = cloudShape(p, cover);
    if (d <= 0.0) return 0.0;
    vec2 xz = p.xz + cloudWind() * 1.4;
    float detail = textureLod(noise3d, vec3(xz.x, p.y, xz.y) / 110.0, 0.0).g;
    return remap(d, detail * 0.34 * (1.0 - d * 0.6), 1.0, 0.0, 1.0);
}

// 地面上某一點被雲擋掉多少方向光（1 = 沒被擋）
float cloudShadow(vec3 worldPos, vec3 l) {
#ifndef VOLUMETRIC_CLOUDS
    return 1.0;
#else
    float mid = CLOUD_BOTTOM + 130.0;
    vec3 p = worldPos + l * ((mid - worldPos.y) / max(l.y, 0.12));
    return exp(-cloudShape(vec3(p.x, mid, p.z), cloudCover()) * 4.5);
#endif
}

// 雲裡的光：往光源方向的光學深度 od 衰減後，被水滴散射向視線（前向強、背向弱）；
// 多次散射用幾個越來越寬、越來越不衰減的倍頻近似（Wrenninge 2015）
float cloudPhase(float cosTheta, float od) {
    float sum = 0.0, a = 1.0, b = 1.0, g = 1.0;
    for (int k = 0; k < 3; k++) {
        sum += a * exp(-CLOUD_SIGMA * od * b) * mix(phaseHG(cosTheta, 0.8 * g), phaseHG(cosTheta, -0.3 * g), 0.25);
        a *= 0.55; b *= 0.35; g *= 0.5;
    }
    return sum;
}

// 沿視線穿過雲層。回傳 rgb = 散射進視線的光，a = 透射率；cloudDist = 雲的加權平均距離（大氣透視與重投影用）
vec4 marchClouds(vec3 camW, vec3 dir, float dither, vec3 l, vec3 lightCol, vec3 ambient, out float cloudDist) {
    cloudDist = 0.0;
    float t0, t1;
    if (camW.y < CLOUD_BOTTOM) {
        if (dir.y < 0.005) return vec4(0.0, 0.0, 0.0, 1.0);
        t0 = (CLOUD_BOTTOM - camW.y) / dir.y; t1 = (CLOUD_TOP - camW.y) / dir.y;
    } else if (camW.y > CLOUD_TOP) {
        if (dir.y > -0.005) return vec4(0.0, 0.0, 0.0, 1.0);
        t0 = (CLOUD_TOP - camW.y) / dir.y; t1 = (CLOUD_BOTTOM - camW.y) / dir.y;
    } else {
        t0 = 0.0;
        t1 = abs(dir.y) < 0.005 ? 4000.0 : (dir.y > 0.0 ? (CLOUD_TOP - camW.y) / dir.y : (CLOUD_BOTTOM - camW.y) / dir.y);
    }
    if (t0 > 14000.0) return vec4(0.0, 0.0, 0.0, 1.0);
    t1 = min(t1, t0 + 4000.0);
    float cover = cloudCover();
    // 斜看時視線在雲層裡走得很長：步數跟著路徑長度增加（每步約 40 格，最多選項值的 2.5 倍），不然雲會被切成一條條
    int steps = int(clamp((t1 - t0) / 40.0, float(CLOUD_STEPS), float(CLOUD_STEPS) * 2.5));
    float dt = (t1 - t0) / float(steps);
    float t = t0 + dt * dither;
    float cosTheta = dot(dir, l);
    vec3 scat = vec3(0.0);
    float T = 1.0, distSum = 0.0, wSum = 0.0;
    for (int i = 0; i < CLOUD_STEPS * 3; i++) {
        if (i >= steps) break;
        vec3 p = camW + dir * t;
        float d = cloudDensity(p, cover);
        if (d > 0.002) {
            // 往光源方向三步，量出光到這裡之前穿過多少雲
            float od = cloudShape(p + l * 30.0, cover) * 45.0
                     + cloudShape(p + l * 90.0, cover) * 75.0
                     + cloudShape(p + l * 210.0, cover) * 150.0;
            float h = saturate((p.y - CLOUD_BOTTOM) / (CLOUD_TOP - CLOUD_BOTTOM));
            vec3 Li = lightCol * cloudPhase(cosTheta, od) + ambient * (0.35 + 0.65 * h);
            float Ts = exp(-CLOUD_SIGMA * d * dt);
            float w = T * (1.0 - Ts);
            scat += Li * w;
            distSum += t * w; wSum += w;
            T *= Ts;
            if (T < 0.02) break;
        }
        t += dt;
    }
    cloudDist = wSum > 0.0 ? distSum / wSum : t0;
    return vec4(scat, T);
}
