// S1mp1e Real 渲染器 — 體積雲（光影包 clouds.glsl 的步進部分）：積雲層的密度場、雲內的光（Beer-Lambert 衰減、
// 前向散射、多次散射近似）。密度 = 2D 覆蓋圖 × 高度剖面，再用 3D 噪聲侵蝕出雲的形狀與邊緣細節。
// 要先 #define REAL_NOISE3D 再 include noise.glsl。
#ifndef REAL_CLOUDS_GLSL
#define REAL_CLOUDS_GLSL

// 完整密度：形狀再被高頻細節從邊緣侵蝕
// 兩個尺度的 Worley 把雲的表面推進去：大泡（約 19 格，最多 42 格深）、靠近表面再加小泡（6 格左右，最多 16 格深）。
// 上面是一顆顆鼓出來的花椰菜（挖掉泡和泡之間的縫），雲底是絲狀的（挖掉泡的中間）
float cloudDetail(vec3 p, float sd) {
    vec2 xz = p.xz + cloudWind() * 1.4;
    float k = saturate((p.y - CLOUD_BOTTOM) * (7.0 / 400.0));
    float g = noise3dSample(vec3(xz.x, p.y, xz.y) / 150.0).g;
    sd -= mix(0.35 + 0.3 * g, 1.0 - g, k) * 42.0;
    if (sd <= 0.0) return 0.0;
    if (sd < 32.0) sd -= (1.0 - noise3dSample(vec3(xz.x, p.y, xz.y) / 52.0 + vec3(0.37, 0.11, 0.61)).g) * 16.0 * (0.3 + 0.7 * k);
    return saturate(sd * (1.0 / 16.0));
}
float cloudDensity(vec3 p, float cover) {
    float sd = cloudSdf(p, cover);
    return sd <= 0.0 ? 0.0 : cloudDetail(p, sd);
}

// 雲裡的光：往光源方向的光學深度 od 衰減後，被水滴散射向視線（前向強、背向弱）；
// 多次散射用幾個越來越寬、越來越不衰減的倍頻近似（Wrenninge 2015）：第 k 個倍頻的權重 0.97^k、衰減 0.45^k、各向異性 0.5^k，
// 四個倍頻——以前是三個（0.55^k、0.35^k），受光面的亮度只有白色方塊的三分之一：真正的積雲反射六到八成的陽光，是天上最白的東西。
// 相位函數只跟視線與光的夾角有關，整條視線都一樣：各倍頻的相位（乘上權重）在迴圈外先算好（cloudPhases）
vec4 cloudPhases(float cosTheta) {
    vec4 ph;
    float g = 1.0;
    for (int k = 0; k < 4; k++) {
        ph[k] = mix(phaseHG(cosTheta, 0.8 * g), phaseHG(cosTheta, -0.3 * g), 0.25);
        g *= 0.5;
    }
    return ph * vec4(1.0, 0.97, 0.941, 0.913);
}
float cloudPhase(vec4 ph, float od) {
    return dot(ph, exp(vec4(-1.0, -0.45, -0.2025, -0.0911) * (CLOUD_SIGMA * od)));
}
// 從地面反射上來、照亮雲底的光（陽光與天空光照在平均反照率 0.12 的地面上）。下雨時地面照不到直射光（atmo_const.fsh 的 bodyLight）
vec3 cloudGroundLight(vec3 lightCol, vec3 l) {
    // 地面越白（雪地：rf_weather2.w 的反照率 0.75），照亮雲底的光越多（ice blink：雪原上的雲底發白）
    float gA = rf_weather2.w > 0.0 ? rf_weather2.w * 5.0 : 1.0;
#ifdef AB_RAINBEAM
    return (lightCol * max(l.y, 0.0) + skyIrradianceUp()) * (vec3(0.0155, 0.0172, 0.0129) * gA);
#else
    return (lightCol * (max(l.y, 0.0) * (1.0 - smoothstep(0.0, 0.7, rainStrength))) + skyIrradianceUp()) * (vec3(0.0155, 0.0172, 0.0129) * gA);
#endif
}

// 厚雲層的漫射透射（two-stream 近似：Td = 1 / (1 + 0.75 (1 − g) τ)，g ≈ 0.85）：雲頂照到的光（直射加天空光）到雲底剩多少。
// 晴天的積雲照舊（1）；下雨的雲層 τ 約 15 → 37%，雷雨的積雨雲 τ 約 100 → 8%：雷雨比下雨暗兩級，雲底灰黑。以前雲底不管多厚都是
// 晴空天光的 0.4 倍——雷雨的天和下雨一樣亮
float stormDiffuseT() {
#ifdef AB_RAINBEAM
    return 1.0;
#else
    float tau = mix(15.0, 100.0, saturate(rf_weather.z));
    return mix(1.0, 1.0 / (1.0 + 0.1125 * tau), saturate(rainStrength));
#endif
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
    float cover = cloudCoverNow();
    float farCloud = smoothstep(2000.0, 8000.0, t0);   // 遠方的雲大半已融進地平線的霧霾（far 是 frame.glsl 的巨集：載入範圍）
    float cosTheta = dot(dir, l);
    vec4 ph = cloudPhases(cosTheta);
    vec3 ground = cloudGroundLight(lightCol, l);
    float tdStorm = stormDiffuseT();
    // 「糖粉」效果（Horizon Zero Dawn 的 Beer–Powder；寫法照 Photon）：雲邊緣稀薄的地方，光還沒在裡面散射幾次就出去了，
    // 背著太陽看時雲的邊緣比裡面暗，雲才有一團團的立體感。迎著太陽看時邊緣反而透亮（銀邊），所以越朝太陽越淡掉
    float powderFade = 0.8 * sqr(cosTheta * 0.5 + 0.5);
    vec3 scat = vec3(0.0);
    float T = 1.0, distSum = 0.0, wSum = 0.0;
    // 步長照距離場（Nubis³ 的作法）：在雲外跨「離雲大約還有多遠」，在雲裡走小步（近處 14 格、遠處照距離放大）。以前整條視線
    // 等距走 14–35 步（每步 30–40 格）：雲的表面只有十幾格厚，踩不踩得到全看運氣，雜訊大、細節糊掉；步數差不多，雜訊少得多
    float t = t0 + max(14.0, t0 * 0.012) * dither;
    for (int i = 0; i < 48; i++) {
        if (t >= t1) break;
        vec3 p = camW + dir * t;
        float dt = max(14.0, t * 0.012);
        float sd = cloudSdf(p, cover);
        if (sd < 0.0) {
            t += clamp(-sd, dt, 300.0);
            continue;
        }
        float d = cloudDetail(p, sd);
        if (d > 0.002) {
            // 往光源方向三步，量出光到這裡之前穿過多少雲（遠方的雲只走兩步：近的那一步的細節在遠處看不出來）。
            // 最近的一步用完整的密度（含小泡）：一顆顆泡自己有受光面和陰影
            float od = cloudShape(p + l * 90.0, cover) * 75.0 + cloudShape(p + l * 210.0, cover) * 150.0;
            float h = saturate((p.y - CLOUD_BOTTOM) / (CLOUD_TOP - CLOUD_BOTTOM));
            od += farCloud < 0.5 ? cloudDensity(p + l * 22.0, cover) * 45.0 : od * (45.0 / 225.0);
            float powder = mix(1.0 - exp(-d * 6.0), 1.0, 0.35 + powderFade);
            // 下雨時雲頂照到的光往下透到雲底只剩 tdStorm（雲裡的高度 h 從 0 到 1 漸漸回到全亮）
            vec3 Li = (lightCol * (cloudPhase(ph, od) * powder) + ambient * (0.40 + 0.94 * h)) * mix(tdStorm, 1.0, h) + ground * (1.0 - h);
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

// 卷雲：約 6000 格高的冰晶薄層，高空的風把它拉成長長的絲。大尺度的噪聲決定哪裡有（一片片、十公里大），順風方向拉長四倍的
// 三層噪聲是羽毛狀的絲，整片再被慢慢推彎（推彎的梯度要比絲的梯度小，不然會捲成一圈圈的渦，見 scratchpad 的離線預覽）。
// 冰晶強烈向前散射：太陽旁邊的卷雲最亮。回傳預乘的顏色與不透明度；tc：離卷雲多遠
// 中層雲（2026-12-04）：高積雲（一團團排成列的小雲塊，一塊約 40–60 格、從地面看 1°–2°）與高層雲（覆蓋多時連成灰白的一片，
// 太陽像隔著毛玻璃的白盤）。一層 2D 的雲（和卷雲同一套作法，Photon 的 altocumulus 的便宜版）：大尺度的覆蓋範圍（隨風飄）、
// 兩層扭曲過的噪聲做雲塊；光照用朝太陽偏移的一點估自陰影（雲塊迎光那側亮、背光那側暗）、powder（薄的邊緣亮）、
// 前向散射的銀邊。比積雲高很多：黃昏時積雲已經在地影裡，它還被照成粉橙色（火燒雲）。積雲之後、卷雲之前合成
const float ALTO_ALT = 2400.0;
float altoPuffs(vec2 p) {
    vec2 qq = p * vec2(1.0 / 430.0, 1.0 / 360.0);
    float t = frameTimeCounter;
    return noise3dSample(vec3(qq.x, t * 0.0009, qq.y)).g * 0.72
         + noise3dSample(vec3(qq.x * 2.7 + 0.31, t * 0.0013 + 0.5, qq.y * 2.7 + 0.17)).g * 0.28;
}
vec4 altoLayer(vec3 cam, vec3 dirW, vec3 sunW, vec3 sunC, out float ta) {
    ta = (ALTO_ALT - cam.y) / max(dirW.y, 1e-3);
#ifdef AB_NOALTO
    return vec4(0.0);
#endif
    if (cam.y > ALTO_ALT - 10.0 || dirW.y < 0.02) return vec4(0.0);
    vec2 w = cam.xz + dirW.xz * ta + cloudWind() * 2.6;
    // 覆蓋範圍：一片片幾萬格大的高積雲區（潮濕時多、乾燥時少、下雨時連成一片高層雲）
    float hum = humidity();
    float cov = textureLod(noise2d, w * (1.0 / 52000.0) + vec2(0.17, 0.71), 0.0).b + (hum - 0.5) * 0.30 + rainStrength * 0.45;
    cov = max(smoothstep(0.50, 0.78, cov), rf_dev.y);   // DevShot 可以強制
    if (cov <= 0.0) return vec4(0.0);
    // 雲塊：Worley 碎形（noise3d 的 G，泡的中心值高）的一個切面——一格一團圓圓的小雲（綿羊雲，約 50 格一團），切面隨時間
    // 慢慢移（雲塊長大、散掉）；座標先用大尺度噪聲扭曲（打散重複），順風拉長一點（高空風切），再疊一層輕輕的波紋（波狀高積雲）。
    // 第一版用兩層 2D 噪聲乘上規則的正弦條紋：整片天空像浪板
    vec2 q = vec2(w.x * 0.8 + w.y * 0.6, w.y * 0.8 - w.x * 0.6);
    vec2 warp = (textureLod(noise2d, q * (1.0 / 4100.0) + vec2(0.29, 0.53), 0.0).rg - 0.5) * 140.0;
    float puff = altoPuffs(q + warp);
    float rows = 0.9 + 0.1 * sin(q.y * (TAU / 230.0) + warp.x * 0.05);
    float sheet = smoothstep(0.55, 1.0, cov);   // 覆蓋多：雲塊連成一片（高層雲）
    float d = smoothstep(0.62 - 0.22 * cov, 0.86 - 0.12 * cov, puff * rows);
    d = mix(d, 0.55 + 0.45 * d, sheet) * cov;
    if (d <= 0.002) return vec4(0.0);
    float tau = d * 2.6;
    float a = 1.0 - exp(-tau);
    // 自陰影：往太陽的方向（水平投影）偏一點再取一次雲塊——迎光那側薄、背光那側被自己擋住
    vec2 lq = q + warp + vec2(sunW.x * 0.8 + sunW.z * 0.6, sunW.z * 0.8 - sunW.x * 0.6) * (22.0 / max(abs(sunW.y), 0.12));
    float dL = mix(smoothstep(0.62 - 0.22 * cov, 0.86 - 0.12 * cov, altoPuffs(lq) * rows), 1.0, sheet * 0.6) * cov;
    float lightT = exp(-(0.6 * d + 1.4 * dL) * 1.6);
    float powder = 1.0 - exp(-2.0 * tau);
    float c = dot(dirW, sunW);
    float phase = mix(phaseHG(c, 0.62), phaseHG(c, -0.25), 0.25) * 4.0;
    vec3 Li = sunC * (phase * lightT * mix(1.0, powder, 0.6) * 0.9) + skyIrradianceUp() * (0.30 / PI) * (1.0 - 0.35 * d) * 3.0;
#ifndef AB_NOCORONA
    // 月華（corona）：雲滴的 Fraunhofer 繞射——日、月外面一圈藍白的光暈，再外面一兩圈淡淡的彩環（紅在外）。
    // p(θ) = (ka)²/4π·[2J1(x)/x]²，x = ka·sinθ（k = 2π/λ）；中心用高斯、外面用 J1 的漸近式 2.546/x³·cos²(x − 3π/4)，
    // 水滴大小不一，越外圈越平均（彩環只剩一兩圈）。雲越薄水滴越小、圈越大（雲邊的彩虹色帶）；只有薄雲看得到（τe^−τ）。
    // 中層雲是水滴雲（冰晶的卷層雲出的是 22° 暈，不是月華）。夜裡傳進來的光源是月亮：月亮外的彩環最常見
    if (c > 0.978) {   // 12° 以內
        vec3 ka = TAU * mix(2.0, 6.0, d) / vec3(0.65, 0.55, 0.45);
        vec3 x = ka * sqrt(max(1.0 - c * c, 0.0));
        vec3 cr = cos(x - 2.356);
        vec3 A = mix(exp(-0.25 * x * x), 2.546 / (x * x * x + 1e-3) * mix(cr * cr, vec3(0.5), smoothstep(6.0, 14.0, x)), smoothstep(2.5, 4.0, x));
        // 一半的消光是繞射（其餘進 HG 那部分）；中心夾住（和太陽圓盤、光暈重疊的地方本來就過曝）
        Li += sunC * min(ka * ka * (0.25 / PI) * A, vec3(40.0)) * (tau * exp(-tau)) * smoothstep(0.978, 0.985, c);
    }
#endif
    // 遠的一樣融進地平線的霧霾（和卷雲同一個係數）；貼近地平線淡掉
    float hz = exp(-ta * 0.00009 * FOG_DENSITY);
    a *= smoothstep(0.02, 0.08, dirW.y);
    return vec4(Li * a * hz + horizonRadiance() * (a * (1.0 - hz)), a);
}

vec4 cirrusLayer(vec3 cam, vec3 dirW, vec3 sunW, vec3 sunC, out float tc) {
    tc = (CIRRUS_ALT - cam.y) / max(dirW.y, 1e-3);
#ifdef AB_NOCIRRUS
    return vec4(0.0);
#endif
    vec2 w = cam.xz + dirW.xz * tc + cloudWind() * 4.0;
    float amount = mix(0.36, 0.58, humidity());
    float cover = smoothstep(0.42, 0.62, textureLod(noise2d, w * (1.0 / 90000.0), 0.0).r + (amount - 0.5) * 0.36) * (1.0 - rainStrength);
    // 卷層雲：薄薄勻勻的一層冰晶（某些地方、潮濕時才有），看不太出雲，但太陽、月亮外面會有一圈 22° 的暈
    float veil = smoothstep(0.50, 0.64, textureLod(noise2d, w * (1.0 / 300000.0) + 0.31, 0.0).r + (humidity() - 0.5) * 0.12) * (1.0 - rainStrength) * 0.16;
    veil = max(veil, rf_dev.x);   // DevShot 強制的卷層雲（冰暈的測試）
    // 卷積雲（魚鱗天，Photon 1.1 也有）：同一個高度上一片片、一粒粒小雲排成波紋（高空的風切把它們排成一列列）；
    // 一粒約一百格（從地面看不到 1°），太遠（視線斜）時細節比像素小，淡掉
    float ccCover = 0.0;
#ifndef AB_NOCIRROCU
    ccCover = smoothstep(0.56, 0.70, textureLod(noise2d, w * (1.0 / 70000.0) + vec2(0.63, 0.17), 0.0).g + (humidity() - 0.5) * 0.14)
            * (1.0 - rainStrength) * (1.0 - smoothstep(30000.0, 60000.0, tc));
#endif
    if (cover <= 0.0 && veil <= 0.0 && ccCover <= 0.0) return vec4(0.0);
    float tau = veil;
    if (ccCover > 0.0) {
        vec2 qc = vec2(w.x * 0.8 + w.y * 0.6, w.y * 0.8 - w.x * 0.6);
        float rows = 0.5 + 0.5 * sin(qc.y * (TAU / 230.0) + textureLod(noise2d, qc * (1.0 / 9000.0), 0.0).r * 7.0);
#ifdef AB_OLDCIRROCU   // 畫面 A/B：以前（兩層雜訊同一個方向，細的那層每 380 格整齊重複一次：天上一格一格的點陣）
        float puff = textureLod(noise2d, qc * (1.0 / 1000.0) + 0.13, 0.0).b * 0.62 + textureLod(noise2d, qc * (1.0 / 380.0) + 0.77, 0.0).a * 0.38;
#else
        // 雜訊貼圖 256² 是重複鋪的：細的那層每 380 格（6000 格高空約 3.6°）一模一樣，排成規則的點陣。打散：大尺度的座標扭曲
        // （約一個週期的幅度，5300 格才變一次）讓每一格都不一樣；細的那層轉 37°、換成和粗的那層不成整數比的 437 格
        vec2 warp = (textureLod(noise2d, qc * (1.0 / 5300.0) + vec2(0.41, 0.29), 0.0).rg - 0.5) * 2.2;
        vec2 q2 = mat2(0.80, -0.60, 0.60, 0.80) * qc;
        float puff = textureLod(noise2d, qc * (1.0 / 1000.0) + 0.13 + warp * 0.38, 0.0).b * 0.62
                   + textureLod(noise2d, q2 * (1.0 / 437.0) + 0.77 + warp, 0.0).a * 0.38;
#endif
        tau += smoothstep(0.52, 0.74, puff * (0.72 + 0.40 * rows)) * ccCover * 0.6;
    }
    if (cover > 0.0) {
        vec2 q = vec2(w.x * 0.8 + w.y * 0.6, w.y * 0.8 - w.x * 0.6);   // 順風、橫風
        vec2 bend = vec2(textureLod(noise2d, q * vec2(1.0 / 60000.0, 1.0 / 34000.0) + vec2(0.4, 0.0), 0.0).r - 0.489,
                         textureLod(noise2d, q * vec2(1.0 / 70000.0, 1.0 / 52000.0), 0.0).b - 0.484);
        q = q * vec2(1.0 / 46000.0, 1.0 / 11000.0) + bend * vec2(0.10, 0.34);
        float body = textureLod(noise2d, q, 0.0).g * 0.60 + textureLod(noise2d, q * vec2(1.7, 3.1) + 0.27, 0.0).a * 0.40;
        body = smoothstep(0.42, 0.76, body);
        if (body > 0.0) tau += body * (0.65 + 0.7 * smoothstep(0.25, 0.85, textureLod(noise2d, q * vec2(2.1, 5.3) + 0.61, 0.0).a)) * cover * 0.36;
    }
    if (tau <= 0.0) return vec4(0.0);
    float a = 1.0 - exp(-tau);
    float c = dot(dirW, sunW);
    vec3 phase = vec3(mix(phaseHG(c, 0.75), 1.0 / (4.0 * PI), 0.5) * 4.0);
    // 22° 的暈（六角冰晶的最小偏向角）：內緣清楚、偏紅，往外慢慢淡掉、偏藍
    if (c > 0.84 && c < 0.945) {
        vec3 d = degrees(acos(c)) - vec3(21.6, 21.9, 22.3);
        phase += 1.1 * smoothstep(-0.5, 0.4, d) * exp(-max(d, 0.0) * 0.62);
    }
#ifndef AB_NOPLATES
    // 平板狀的六角冰晶（卷層雲裡常有，下落時保持水平，2026-12-04）：幻日、環天頂弧、日柱。冰的折射率 1.307（紅）..1.317（藍）
    if (sunW.y > -0.03) {
        float hS = asin(clamp(sunW.y, -1.0, 1.0));   // 太陽的仰角
        float eV = asin(clamp(dirW.y, -1.0, 1.0));   // 視線的仰角
        vec2 hs = normalize(sunW.xz + vec2(1e-5, 0.0)), hv = normalize(dirW.xz + vec2(1e-5, 0.0));
        float dAz = acos(clamp(dot(hs, hv), -1.0, 1.0));   // 和太陽的方位差（0..π）
        const vec3 ICE = vec3(1.307, 1.311, 1.317);
        // 幻日（太陽兩側的亮點）：和太陽同高，方位差 D = 2·asin(n′/2) − 60°，有效折射率 n′ = √(n² − sin²h) / cos h
        // （太陽越高離得越遠：地平線上 22°、仰角 40° 時約 28°，61° 以上消失）。內緣清楚偏紅，往外拖一條白尾巴
        if (hS < 0.95) {
            vec3 np = sqrt(ICE * ICE - sunW.y * sunW.y) / cos(hS);
            vec3 dd = degrees(dAz - (2.0 * asin(min(np * 0.5, vec3(1.0))) - radians(60.0)));
            float ve = degrees(eV - hS) * (1.0 / 1.3);
            float vert = exp(-ve * ve);
            phase += 2.2 * vert * smoothstep(-0.6, 0.3, dd) * exp(-max(dd, vec3(0.0)) * 0.45) * (1.0 - smoothstep(0.7, 0.95, hS));
        }
        // 環天頂弧（天頂周圍、朝著太陽那一側的一段倒過來的彩虹）：光從平板的頂面進、側面出（90° 稜鏡），
        // 離天頂 z = acos√(n² − cos²h)；太陽高過 32.2° 就沒有。紅色在下（離天頂遠）
        if (hS < 0.565) {
            vec3 zA = acos(min(sqrt(max(ICE * ICE - cos(hS) * cos(hS), vec3(0.0))), vec3(1.0)));
            vec3 dz = degrees(acos(clamp(dirW.y, -1.0, 1.0)) - zA);
            float sa = degrees(dAz) * (1.0 / 42.0);
            float span = exp(-sa * sa);   // 太陽的方位上最亮，往兩邊淡掉
            phase += 1.6 * span * exp(-dz * dz * 1.1) * (1.0 - smoothstep(0.45, 0.565, hS)) * smoothstep(-0.02, 0.08, hS);
        }
        // 日柱：平板上下兩面把光反射下來（晶體晃 1–3°），太陽很低時太陽上方一道直直的光柱
        if (hS < 0.2) {
            float az = degrees(dAz) * cos(eV), up = degrees(eV - hS);
            phase += 1.4 * exp(-az * az * 0.8) * smoothstep(-1.0, 0.5, up) * exp(-max(up, 0.0) * 0.16) * (1.0 - smoothstep(0.05, 0.2, hS));
        }
    }
#endif
    vec3 Li = sunC * phase + skyIrradianceUp() * 0.28;
    float hz = exp(-tc * 0.00006 * FOG_DENSITY);
    a *= smoothstep(0.015, 0.06, dirW.y);
    return vec4(Li * a * hz + horizonRadiance() * (a * (1.0 - hz)), a);
}

#endif
