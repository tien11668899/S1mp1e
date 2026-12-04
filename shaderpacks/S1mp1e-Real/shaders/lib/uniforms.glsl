// S1mp1e Real — 所有程式共用的 uniform 與空間轉換（取樣器由各模組自己宣告）。

uniform mat4 gbufferProjection;
uniform mat4 gbufferProjectionInverse;
uniform mat4 gbufferModelView;
uniform mat4 gbufferModelViewInverse;
uniform mat4 gbufferPreviousProjection;
uniform mat4 gbufferPreviousModelView;
uniform mat4 shadowModelView;
uniform mat4 shadowModelViewInverse;
uniform mat4 shadowProjection;
uniform mat4 shadowProjectionInverse;
uniform vec3 cameraPosition;
uniform vec3 previousCameraPosition;
uniform vec3 sunPosition;
uniform vec3 moonPosition;
uniform vec3 shadowLightPosition;
uniform vec3 fogColor;
uniform vec4 entityColor;
uniform vec4 lightningBoltPosition;   // xyz：閃電相對相機的位置，w > 0 表示正在打雷
uniform float viewWidth;
uniform float viewHeight;
uniform float near;
uniform float far;
uniform float frameTime;
uniform float frameTimeCounter;
uniform float sunAngle;
uniform float rainStrength;
uniform float wetness;
uniform float blindness;
uniform float darknessFactor;
uniform int frameCounter;
uniform int worldTime;
uniform int worldDay;
uniform int moonPhase;
uniform int isEyeInWater;
uniform int renderStage;
uniform int heldBlockLightValue;
uniform int heldBlockLightValue2;
uniform ivec2 eyeBrightnessSmooth;
// 生態域（shaders.properties 的自訂 uniform；biomeValid = 0 表示這個版本的 Iris 沒提供，改用溫帶的預設值）
uniform float biomeValid;
uniform float biomeHumidity;      // 0 乾（沙漠）.. 1 濕（叢林、沼澤）
uniform float biomeTemperature;   // 約 -0.5 冰原 .. 2 沙漠
// TAA 的次像素偏移（裁切空間；shaders.properties 依 frameCounter 從 Halton(2,3) 序列算出）
uniform float taaJitterX;
uniform float taaJitterY;

// 螢幕 uv ＋ 深度 → 視角空間
vec3 screenToView(vec2 uv, float depth) {
    vec4 p = gbufferProjectionInverse * vec4(vec3(uv, depth) * 2.0 - 1.0, 1.0);
    return p.xyz / p.w;
}
vec3 viewToScreen(vec3 viewPos) {
    vec4 c = gbufferProjection * vec4(viewPos, 1.0);
    return c.xyz / c.w * 0.5 + 0.5;
}
// 視角空間 → 玩家空間（以相機為原點、世界方向）
vec3 viewToPlayer(vec3 viewPos) { return mat3(gbufferModelViewInverse) * viewPos + gbufferModelViewInverse[3].xyz; }
vec3 viewDirToWorld(vec3 v) { return mat3(gbufferModelViewInverse) * v; }

// 生態域的濕度與溫度（Iris 沒提供時用溫帶值）
float humidity() { return biomeValid > 0.5 ? saturate(biomeHumidity) : 0.5; }
float temperature() { return biomeValid > 0.5 ? biomeTemperature : 0.7; }

// 一個螢幕像素的張角（弧度）
float pixelAngle() { return 2.0 / (gbufferProjection[1][1] * viewHeight); }
