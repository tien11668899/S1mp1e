// S1mp1e Real — 光照：方向光（太陽、月亮、末地的吸積盤）、天空光、方塊光、閃電、反彈光，前向著色時每個片段算一次。
// 光的數值是本光影的物理單位（大氣頂端的太陽 = 100），表面回傳出射輻射亮度。
#ifndef REAL_LIGHTING_GLSL
#define REAL_LIGHTING_GLSL

// 火把等方塊光：火焰是點光源——遊戲的光照等級代表離光源幾格（每格降一級），平方反比給出那裡的光；
// 再加一點線性項讓光的邊緣看得清楚，等級 0 時剛好歸零
float blockLightK(float blockLm) {
    float l = saturate(blockLm);
    float d = 15.0 * (1.0 - l);
    return 12.0 * max(1.0 / ((d + 1.0) * (d + 1.0)) - 1.0 / 256.0, 0.0) + 0.15 * l * l;
}
// 這個片段的方塊光顏色：預設是火光色；附近有彩色的光源時（靈魂火把、紅石、海燈籠…）地形、實體的著色器先換掉
// （light_volume.glsl 的 blockLightColourAt）。亮度照舊是原版的光照等級
vec3 g_blockLightColour = BLOCKLIGHT_COLOR;
// 夜視藥水（rf_weather2.y：原版的 nightVisionScale，效果最後十秒閃爍）：原版把光照圖整個提亮，洞穴、夜裡到處都看得見——
// 這裡加一道中性的白光照到每個表面（約滿等級方塊光的六成；乘環境光遮蔽，不被方塊光陰影擋），曝光跟著調過來
vec3 nightVisionLight() { return vec3(rf_weather2.y * 7.0); }
float g_blockShadow = 1.0;   // 方塊光的乘數（gtao.fsh 的方塊光陰影 × 圓形衰減，terrain.fsh 從反彈光緩衝的 a 讀；1 = 照原版）
vec3 blockLight(float blockLm) { return g_blockLightColour * blockLightK(blockLm); }
// 方塊光的高光（terrain.fsh 的 blockSpecSource 填）：xyz 從表面到最亮的那個光源的中心（格），w 光源的半徑（0 = 沒有）；
// g_blockSpecK 高光的乘數（被擋住的程度、附近的倒影已經映出那個光源的部分）
vec4 g_blockSpec = vec4(0.0);
float g_blockSpecK = 1.0;

// 方塊光的高光：火把、燈籠、螢石、岩漿映在濕石磚、金屬、水面上的亮點。Karis 2013 的球形光源：光球上離反射方向最近的
// 那一點當光的方向，GGX 的 D 乘上 (α / α')²、α' = α + 半徑 / (2 · 距離)，補回光源有大小造成的變寬（能量不變）。
// 亮度用這一點的方塊光照度（原版的光照等級；附近幾個光源時大多是最亮的那個貢獻的）
vec3 blockSpecular(vec3 n, vec3 v, float NdotV, float alpha, vec3 f0, float blockLm) {
    vec3 Lc = g_blockSpec.xyz;
    vec3 Rr = reflect(-v, n);
    vec3 cr = dot(Lc, Rr) * Rr - Lc;
    vec3 lB = normalize(Lc + cr * saturate(g_blockSpec.w * inversesqrt(max(dot(cr, cr), 1e-8))));
    float nlB = dot(n, lB);
    if (nlB <= 0.0) return vec3(0.0);
    vec3 hB = normalize(v + lB);
    float aB = min(alpha + g_blockSpec.w * 0.5 * inversesqrt(max(dot(Lc, Lc), 1e-4)), 1.0);
    vec3 FB = fresnelSchlick(saturate(dot(v, hB)), f0);
    return blockLight(blockLm) * FB * (g_blockSpecK * nlB * sqr(alpha / aB) * ggxDV(saturate(dot(n, hB)), NdotV, max(nlB, 0.001), alpha));
}

// 手上的光源（Java 寫入 rf_heldLight）：右手邊的一個點光源。亮度照原版方塊光的規則（光照等級每格少一級、blockLight 的
// 平方反比曲線，放在地上的火把和拿在手上的一樣亮），再乘上表面朝向光的程度（留兩成五：光也會被附近的東西反彈過來）；
// 光滑的表面有高光。火焰會微微閃（兩個不同頻率的正弦，±4.5%；整個光源一起閃，因為它就是一團火）
// REAL_LITE：手上沒拿光源、沒下雨時用的那組地形管線（Real.terrainFull）——這段整個不編進去。只是靠 rf_heldLight 跳過的話，
// 光是程式碼在裡面，地形就多花約 0.013 ms（同一場 A/B：實心 0.273 → 0.266、鏤空 0.156 → 0.150；暫存器用量）
vec3 heldLightAt(vec3 playerPos, vec3 n, vec3 v, vec3 albedo, float smoothness, vec3 f0) {
#if defined AB_NOHELD || (defined REAL_LITE && !defined REAL_MID)   // 效能 A/B；晴天、沒拿光源的管線（中間版 REAL_MID 有）
    return vec3(0.0);
#endif
    float w = rf_heldLight.w;
    if (w < 0.5) return vec3(0.0);
    float kind = floor(w * (1.0 / 16.0)), level = w - kind * 16.0;
    vec3 d = rf_heldPos.xyz - playerPos;   // 手的位置（相機的右下前方，Java 算好）
    float invD = inversesqrt(max(dot(d, d), 1e-6));
    float dist = dot(d, d) * invD;
    float lmH = (level - dist - 0.5) * (1.0 / 15.0);
    if (lmH <= 0.0) return vec3(0.0);
    vec3 L = d * invD;
    float flicker = kind != 1.0 ? rf_heldPos.w : 1.0;   // 火焰的閃爍（Java 算好：兩個不同頻率的正弦，±4.5%）
    vec3 E = (kind == 0.0 ? BLOCKLIGHT_COLOR : rf_heldLight.rgb) * (blockLightK(lmH) * flicker);
    float nl = saturate(dot(n, L));
    vec3 c = albedo / PI * E * (0.25 + 0.75 * nl);
    if (smoothness > 0.02 && nl > 0.0) {
        vec3 h = normalize(v + L);
        float alpha = max(sqr(1.0 - smoothness), 0.002);
        c += E * (fresnelSchlick(saturate(dot(v, h)), f0) * ggxDV(saturate(dot(n, h)), clamp(dot(n, v), 0.001, 1.0), max(nl, 0.001), alpha) * nl);
    }
    return c;
}

// 閃電：一條從地面到雲的放電通道，瞬間把周圍照亮（平方反比，加上被雲和空氣散射回來的光）
vec3 lightningLight(vec3 playerPos, vec3 n) {
#ifdef REAL_LITE   // 晴天的地形管線：沒有雷雨就沒有閃電
    return vec3(0.0);
#endif
    // 雲裡的閃光（w ≥ 2）沒有落地的通道：只透過天空照度（大氣常數的 lightningCloudGlow）照亮露天的地方
    if (lightningBoltPosition.w < 0.5 || lightningBoltPosition.w > 1.5) return vec3(0.0);
    vec3 lp = lightningBoltPosition.xyz;
    lp.y = clamp(playerPos.y, lp.y, lp.y + 160.0);   // 通道上離這個點最近的位置
    vec3 d = lp - playerPos;
    float d2 = dot(d, d);
    float nl = max(dot(n, d * inversesqrt(d2 + 1e-3)), 0.0) * 0.8 + 0.2;
    return vec3(0.72, 0.80, 1.0) * (8.0e3 / (d2 + 400.0)) * nl;
}

#if defined NETHER
// 地獄：沒有天空也沒有方向光，只有被岩漿照亮的煙霧（nether.glsl 的 netherAmbient：越靠近岩漿海越亮越橘，朝下的面多一點）
#include <liquidglass:real/nether.glsl>
#ifdef AB_NONETHER   // 畫面 A/B：以前到處一樣的環境光
vec3 dimensionAmbientAt(float y, vec3 n, float blockLm) { return srgbToLinear(fogColor) * 1.2 + vec3(0.02, 0.012, 0.008); }
#else
vec3 dimensionAmbientAt(float y, vec3 n, float blockLm) { return netherAmbient(y, n, blockLm); }
#endif
#elif defined END
// 末地（IterationT 的光照，見 end_iterationt.glsl）：黑洞的吸積盤是唯一的光源，6000 K 的白光；
// 環境光很弱、沒有顏色，朝上和朝光源的面亮一點（原作 0.005 × (n.y·0.35 + 0.75) × (n·l·0.3 + 0.7)，換到本光影的單位）
const vec3 END_LIGHT = vec3(1.0880, 0.9786, 0.9530) * 2.6;
vec3 directLightColor() { return END_LIGHT; }
vec3 skyAmbient(vec3 n, float skyLm) { return vec3((n.y * 0.35 + 0.75) * (dot(rf_lightDir.xyz, n) * 0.3 + 0.7) * 0.2); }
vec3 skyReflection(vec3 r) { return vec3(0.004); }
#else
// 照到表面的天空光：頭頂的天穹（依光照圖的天空可見度）＋ 地面反彈上來的光
// 渲染器版：地面反彈改成物理的量——地面（反照率約 0.2）收到的太陽光與天空光，朗伯反射後照到朝下或側面的表面。
// 還沒有反射陰影圖的一次反彈之前，背光的牆面全靠這一項，太小的話背光面會黑得不自然。
// 地面反彈的照度（反照率 0.2）是每幀的常數：大氣常數 pass 的第 8 格算好（以前每個像素重算一次）。
// 天空本身不是各方向一樣亮（黃昏時太陽那一側亮得多、偏橘）：第 9、10 格是天空照度的水平分量（一階球諧），
// 朝太陽的牆多收到暖色的天光、背對的少一些（偏藍）。一階近似在很不對稱時會估過頭：留至少一成半的平均值
// 下面的地面被太陽照到幾成（地面反彈光的日月光那一半乘它）。shadeSurface 照世界尺度的天空可見度設：樹冠、屋簷底下的地面
// 照不到太陽（Monsi–Saeki：樹冠下的地面只收到開闊處的 5–30%），從那裡反上來的只剩天空光那一半——以前樹冠的底面被
// 「曬滿太陽的草地」照得一片淡綠、樹蔭很平。其他呼叫者（實體、遠景、水面的天空反射）照舊是 1：開闊的地面
float g_groundSun = 1.0;
// 夜裡月光、夜空的光照到的顏色：視桿接手，褪色、偏藍綠。月光下的地面約 0.01–0.02 cd/m²（這裡的單位把夜晚加強了約 480 倍
// 才看得見），CIE 191 的介觀權重 m ≈ 0.2：紅色變暗、綠色偏青、整片藍灰。只用在天然的光（月光、天空光、反彈光）照到的那一份：
// 火把、燈籠照到的另外加，保留暖色（最後合成的 purkinje 照像素的亮度再褪一點，兩者合起來月光下約八成是視桿）。
// 以前只有最後合成那一步：月光照的紅磚還是正紅色、鑽石劍還是青色（視桿只接手四成）。黃昏照太陽的高度慢慢加上（−1° 到 −11°，
// 和星星一起出現）。AB_OLDPURKINJE = 以前
vec3 nightRod(vec3 c) {
#ifdef AB_OLDPURKINJE
    return c;
#else
    float k = 0.6 * smoothstep(-0.02, -0.20, rf_sunDir.y);
    if (k <= 0.0) return c;
    float rod = max(dot(c, vec3(-0.0602, 0.5437, 0.3599)), 0.0) / 0.8434;
    return mix(c, rod * vec3(0.80, 0.90, 1.0) / 0.886, k);
#endif
}
vec3 skyAmbient(vec3 n, float skyLm) {
    float vis = skyLightCurve(skyLm);
    vec3 up = skyIrradianceUp(), down = atmoConst(8) + atmoConst(13) * g_groundSun;
#ifdef AB_NOSH   // 效能 A/B：只有上下兩項
    return vis * (up * (0.5 + 0.5 * n.y) + down * (0.5 - 0.5 * n.y));
#else
    vec3 e = up * (0.5 + 0.5 * n.y) + down * (0.5 - 0.5 * n.y) + atmoConst(9) * n.x + atmoConst(10) * n.z;
    return vis * max(e, (up + down) * 0.15);
#endif
}
#endif

// 環境（天空）反射的能量：預先積分過的 GGX 對 F0 的比例與偏移（Karis 2014 的行動版近似）。粗糙的表面整體反射得少、
// 斜看時才多一點；金屬（F0 是顏色）反射得多——以前用「菲涅耳 × 光滑度²」，金屬被壓得太暗
vec3 envSpecular(vec3 f0, float roughness, float NdotV) {
    const vec4 c0 = vec4(-1.0, -0.0275, -0.572, 0.022);
    const vec4 c1 = vec4(1.0, 0.0425, 1.04, -0.04);
    vec4 r = roughness * c0 + c1;
    float a004 = min(r.x * r.x, exp2(-9.28 * NdotV)) * r.x + r.y;
    vec2 ab = vec2(-1.04, 1.04) * a004 + r.zw;
    return f0 * ab.x + ab.y;
}

// 環境光遮蔽的多次反彈（Jimenez 2016 的擬合）：被遮住的光在周圍的表面之間彈來彈去，亮的表面（雪、沙、白色混凝土）
// 彈回來的多，牆角不會被壓成一樣的髒灰；暗的表面幾乎不變
vec3 aoMultiBounce(float v, vec3 albedo) {
    vec3 a = 2.0404 * albedo - 0.3324;
    vec3 b = -4.7951 * albedo + 0.6417;
    vec3 c = 2.7552 * albedo + 0.6903;
    return max(vec3(v), ((v * a + b) * v + c) * v);
}

// 鏡面遮蔽（Lagarde 2014，Filament 的寫法）：縫隙、屋簷下、牆角看不到大半個天空，天空的反射也跟著少；
// 越光滑的反射越集中在一個方向（被遮住的機會越小），越斜看越不受影響
// 粗糙度 0.4 以上時指數小於 0.006，pow 幾乎是 1，整個式子就是 ao（誤差 < 0.3%）：樹葉這類粗糙的表面不必做 pow
// （pow 是兩個特殊函數，加上 exp2 一共三個）
float specularAO(float NdotV, float ao, float roughness) {
    if (roughness > 0.4) return ao;
    return saturate(pow(NdotV + ao, exp2(-16.0 * roughness - 1.0)) - 1.0 + ao);
}

// 1 / (方向光三個通道的和)：大氣常數 pass 算好（第 11 格：太陽、月亮各一個），片段不必做除法
#if defined END
float directLightInvSum() { return 1.0 / dot(END_LIGHT, vec3(1.0)); }
#elif !defined NETHER
float directLightInvSum() {
    vec3 a = atmoConst(11);
    return sunAngle < 0.5 ? a.x : a.y;
}
#endif

#ifndef NETHER
// 這個表面的漫反射有多粗糙（common.glsl 的 roughDiffuse）：地形的著色器照材質改，實體的布、皮膚照預設
float g_rough = 0.45;
float g_blockDir = 1.0;   // 方塊光照在貼圖凹凸上的明暗（terrain.fsh：光照等級的梯度指向光源）
float g_LdotV = 0.0;   // 光·視線（shadeSurface 算好，地形的草地迎光再用一次）
// 一個表面受方向光、天空光、反彈光、方塊光與閃電照亮。albedo 為線性；n / v / l 為世界空間，v 指向眼睛。
//   direct：方向光的照度 × 可見度（陰影、染色玻璃、水、雲影都已乘進去）
//   bounce：反彈光的照度（色彩溢出）
//   skyRefl：反射方向的天空輻射亮度（光滑表面才用得到）
//   skyVis：世界尺度的天空可見度（gtao.fsh 的 worldSkyVis：樹冠、山壁、屋頂擋掉多少天空；只乘天空光與天空的反射）
vec3 shadeSurface(vec3 albedo, vec3 n, vec3 v, vec3 l, vec3 direct, vec3 bounce, vec3 skyRefl, vec2 lm, float ao,
                  float smoothness, vec3 f0, bool foliage, vec3 playerPos, float skyVis) {
    float NdotL = dot(n, l);
    float NdotV = clamp(dot(n, v), 0.001, 1.0);
    float nl = saturate(NdotL);
    // 超出陰影貼圖的距離後，改用天空光照等級分辨室外與洞穴
    float far01 = smoothstep(shadowDistance * 0.8, shadowDistance, length(playerPos));
    direct *= mix(1.0, smoothstep(0.55, 0.92, lm.y), far01);

    float LdotV = dot(l, v);
    g_LdotV = LdotV;
#if defined AB_LAMBERT || (defined ALPHA_CUTOUT && defined AB_LEAFLAMBERT)   // 畫面 A/B：以前的朗伯漫反射
    vec3 diffuse = direct * nl;
#elif defined ALPHA_CUTOUT
    // 樹葉、草花：和遠景的樹冠同一個粗糙漫反射（roughDiffuse，r 0.68：以前近處是朗伯、遠處粗糙，背著太陽看時近處的樹林比遠處暗），
    // 加上逆光點的亮斑（hot spot / opposition effect：背著太陽看時，葉子擋住自己的影子，反日點附近亮一圈；Hapke 的
    // B0 / (1 + tan(g/2) / h)，Bréon 2002 量到的半寬 1–2°、幅度 0.03–0.2：B0 0.15、h 0.02）。AB_LEAFLAMBERT = 以前
    // tan(g/2)，g = 光與視線的夾角；11° 外亮斑不到 1.4%，不算（省下開根號與除法：鏤空這段卡在片段）
    float hotK = LdotV > 0.98 ? 1.0 + 0.15 / (1.0 + 50.0 * sqrt((1.0 - LdotV) / (1.0 + LdotV))) : 1.0;
    vec3 diffuse = direct * (nl * roughDiffuse(nl, NdotV, LdotV, 0.68) * hotK);
#else
    vec3 diffuse = direct * (nl * roughDiffuse(nl, NdotV, LdotV, g_rough));
#endif
    if (foliage) {
        // 薄葉片透光：背光的那一面亮起來（朗伯透射），再加上順著光線方向的前向散射——迎著太陽看樹冠、草叢時，
        // 葉子整片透出黃綠色的光（光線穿過葉肉，大多往前散射）
#ifdef AB_NOFORWARD   // 效能 A/B：關掉前向散射
        float forward = 0.0;
#else
        float forward = saturate(dot(-v, l));
        forward *= forward; forward *= forward; forward *= forward;   // ^8：三次乘法（pow 要兩個特殊函數）
#endif
        diffuse += direct * (saturate(-NdotL) * 0.32 + forward * 0.85);
    }
    // 方塊光：光照等級 0 時剛好是 0（blockLightK(0) = 0），就不必算（裡面有一個除法）。Sodium 把光照座標夾在 8/256 以上，
    // 地形的等級 0 也有 0.033：門檻放在等級 1（白天的戶外幾乎每個像素都是等級 0）
    vec3 block = lm.x > 0.07 ? blockLight(lm.x) * (mix(1.0, ao, 0.7) * g_blockDir * g_blockShadow) : vec3(0.0);
#ifndef END   // 末地沒有地面反彈光（skyAmbient 是固定的式子）
    g_groundSun = skyVis;
#endif
#if !defined NETHER && !defined END && !defined AB_OLDPURKINJE
    // 天然的光（日月的直射、天空光、反彈光）照到的那一份夜裡經過 nightRod（視桿：褪色）；方塊光、閃電、夜視藥水照到的保留顏色
    vec3 color = nightRod(albedo / PI * (diffuse + (skyAmbient(n, lm.y) * skyVis + bounce) * aoMultiBounce(ao, albedo)))
               + albedo / PI * (block + lightningLight(playerPos, n) + nightVisionLight() * ao);
#else
    vec3 color = albedo / PI * (diffuse + (skyAmbient(n, lm.y) * skyVis + bounce) * aoMultiBounce(ao, albedo) + block + lightningLight(playerPos, n)
                                + nightVisionLight() * ao);
#endif
    if (smoothness > 0.02) {
        // 鏡面：光源的高光（GGX）加上天空的反射；菲涅耳讓掠射角的反射變強
        float alpha = max(sqr(1.0 - smoothness), 0.002);
        vec3 h = (v + l) * inversesqrt(max(2.0 + 2.0 * LdotV, 1e-6));
        vec3 F = fresnelSchlick(saturate(dot(v, h)), f0);   // 金屬的 F0 帶顏色
        color *= 1.0 - F * smoothness;
        // 背光面、影子裡（nl 或方向光是 0）的高光本來就是 0：不必算 GGX（樹冠裡、背光面大多是這種）
        if (nl > 0.0 && max(direct.r, max(direct.g, direct.b)) > 0.0) {
            color += direct * (F * ggxDV(saturate(dot(n, h)), NdotV, max(nl, 0.001), alpha) * nl);
        }
        color += skyRefl * (envSpecular(f0, 1.0 - smoothness, NdotV) * skyLightCurve(lm.y) * skyVis * specularAO(NdotV, ao, 1.0 - smoothness));
#if (!defined REAL_LITE || defined REAL_MID) && !defined AB_NOBLOCKSPEC
        if (g_blockSpec.w > 0.0) color += blockSpecular(n, v, NdotV, alpha, f0, lm.x);
#endif
    }
    return color;
}
#endif

#endif
