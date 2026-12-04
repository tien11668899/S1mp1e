/* 產生 S1mp1e Real 光影用的可平鋪噪聲材質（raw 位元組，Iris 以 customTexture 載入）：
 *   noise3d.dat  64 x 64 x 64，RG8：R = Perlin-Worley（雲的形狀），G = Worley 碎形（雲邊緣的細節）
 *   noise2d.dat  256 x 256，RGBA8：R = Perlin 碎形（低頻），G = Perlin 碎形（中頻），B = Worley 碎形，A = Perlin 碎形（高頻）
 * 用法：gen_noise.exe <輸出資料夾> */
#include <math.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>

static uint32_t hash3(int x, int y, int z, uint32_t seed) {
    uint32_t h = seed;
    h ^= (uint32_t)x * 0x8da6b343u; h ^= h >> 13;
    h ^= (uint32_t)y * 0xd8163841u; h *= 0x5bd1e995u;
    h ^= (uint32_t)z * 0xcb1ab31fu; h ^= h >> 15;
    h *= 0x27d4eb2du; h ^= h >> 15;
    return h;
}
static float rnd(int x, int y, int z, uint32_t s) { return (hash3(x, y, z, s) & 0xffffff) / 16777216.0f; }
static int wrapi(int a, int p) { a %= p; return a < 0 ? a + p : a; }
static float fade(float t) { return t * t * t * (t * (t * 6.0f - 15.0f) + 10.0f); }
static float lerpf(float a, float b, float t) { return a + (b - a) * t; }
static float clamp01(float v) { return v < 0.0f ? 0.0f : (v > 1.0f ? 1.0f : v); }
static float remap(float v, float a, float b, float c, float d) { return c + (d - c) * clamp01((v - a) / (b - a)); }

static float gradDot(int ix, int iy, int iz, float fx, float fy, float fz, int p, uint32_t s) {
    static const float g[12][3] = {{1,1,0},{-1,1,0},{1,-1,0},{-1,-1,0},{1,0,1},{-1,0,1},{1,0,-1},{-1,0,-1},{0,1,1},{0,-1,1},{0,1,-1},{0,-1,-1}};
    const float *v = g[hash3(wrapi(ix, p), wrapi(iy, p), wrapi(iz, p), s) % 12];
    return v[0] * fx + v[1] * fy + v[2] * fz;
}
/* 週期為 p 的 Perlin 梯度噪聲，約 -1..1 */
static float perlin(float x, float y, float z, int p, uint32_t s) {
    int ix = (int)floorf(x), iy = (int)floorf(y), iz = (int)floorf(z);
    float fx = x - ix, fy = y - iy, fz = z - iz;
    float u = fade(fx), v = fade(fy), w = fade(fz);
    float a = lerpf(gradDot(ix, iy, iz, fx, fy, fz, p, s), gradDot(ix + 1, iy, iz, fx - 1, fy, fz, p, s), u);
    float b = lerpf(gradDot(ix, iy + 1, iz, fx, fy - 1, fz, p, s), gradDot(ix + 1, iy + 1, iz, fx - 1, fy - 1, fz, p, s), u);
    float c = lerpf(gradDot(ix, iy, iz + 1, fx, fy, fz - 1, p, s), gradDot(ix + 1, iy, iz + 1, fx - 1, fy, fz - 1, p, s), u);
    float d = lerpf(gradDot(ix, iy + 1, iz + 1, fx, fy - 1, fz - 1, p, s), gradDot(ix + 1, iy + 1, iz + 1, fx - 1, fy - 1, fz - 1, p, s), u);
    return lerpf(lerpf(a, b, v), lerpf(c, d, v), w);
}
/* 碎形 Perlin：座標 0..1，基頻 freq，回傳約 -1..1 */
static float perlinFbm(float x, float y, float z, int freq, int octaves, uint32_t s) {
    float amp = 1.0f, sum = 0.0f, norm = 0.0f;
    for (int i = 0; i < octaves; i++) {
        sum += amp * perlin(x * freq, y * freq, z * freq, freq, s + i * 131u);
        norm += amp; amp *= 0.55f; freq *= 2;
    }
    return sum / norm;
}
/* 週期為 p 的 Worley：1 - 到最近特徵點的距離（細胞中心亮） */
static float worley(float x, float y, float z, int p, uint32_t s) {
    int ix = (int)floorf(x), iy = (int)floorf(y), iz = (int)floorf(z);
    float best = 9.0f;
    for (int dz = -1; dz <= 1; dz++) for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++) {
        int cx = ix + dx, cy = iy + dy, cz = iz + dz;
        int wx = wrapi(cx, p), wy = wrapi(cy, p), wz = wrapi(cz, p);
        float px = cx + rnd(wx, wy, wz, s), py = cy + rnd(wx, wy, wz, s + 7u), pz = cz + rnd(wx, wy, wz, s + 13u);
        float ddx = px - x, ddy = py - y, ddz = pz - z;
        float d = ddx * ddx + ddy * ddy + ddz * ddz;
        if (d < best) best = d;
    }
    return 1.0f - clamp01(sqrtf(best));
}
static float worleyFbm(float x, float y, float z, int freq, uint32_t s) {
    return worley(x * freq, y * freq, z * freq, freq, s) * 0.625f
         + worley(x * freq * 2, y * freq * 2, z * freq * 2, freq * 2, s + 1u) * 0.25f
         + worley(x * freq * 4, y * freq * 4, z * freq * 4, freq * 4, s + 2u) * 0.125f;
}
static uint8_t to8(float v) { return (uint8_t)(clamp01(v) * 255.0f + 0.5f); }

int main(int argc, char **argv) {
    if (argc != 2) { fprintf(stderr, "usage: gen_noise <out dir>\n"); return 2; }
    char path[1024];

    /* ---- 3D：雲 ---- */
    const int N = 64;
    uint8_t *vol = (uint8_t *)malloc((size_t)N * N * N * 2);
    for (int z = 0; z < N; z++) for (int y = 0; y < N; y++) for (int x = 0; x < N; x++) {
        float u = (x + 0.5f) / N, v = (y + 0.5f) / N, w = (z + 0.5f) / N;
        float pf = lerpf(1.0f, perlinFbm(u, v, w, 4, 5, 11u), 0.5f);
        pf = fabsf(pf * 2.0f - 1.0f);                              /* 鼓脹的 Perlin */
        float wf = worleyFbm(u, v, w, 4, 101u);
        float pw = remap(pf, 0.0f, 1.0f, wf, 1.0f);                /* Perlin-Worley */
        float detail = worley(u * 8, v * 8, w * 8, 8, 201u) * 0.6f + worley(u * 16, v * 16, w * 16, 16, 202u) * 0.4f;
        size_t i = ((size_t)z * N * N + (size_t)y * N + x) * 2;
        vol[i] = to8(pw); vol[i + 1] = to8(detail);
    }
    snprintf(path, sizeof(path), "%s/noise3d.dat", argv[1]);
    FILE *f = fopen(path, "wb");
    if (!f) { fprintf(stderr, "cannot write %s\n", path); return 1; }
    fwrite(vol, 1, (size_t)N * N * N * 2, f); fclose(f);

    /* ---- 2D：覆蓋率、銀河、月面、水坑 ---- */
    const int M = 256;
    uint8_t *img = (uint8_t *)malloc((size_t)M * M * 4);
    for (int y = 0; y < M; y++) for (int x = 0; x < M; x++) {
        float u = (x + 0.5f) / M, v = (y + 0.5f) / M, w = 0.37f;
        size_t i = ((size_t)y * M + x) * 4;
        img[i]     = to8(perlinFbm(u, v, w, 4, 6, 301u) * 0.75f + 0.5f);
        img[i + 1] = to8(perlinFbm(u, v, w, 8, 5, 401u) * 0.75f + 0.5f);
        img[i + 2] = to8(worleyFbm(u, v, w, 8, 501u));
        img[i + 3] = to8(perlinFbm(u, v, w, 32, 3, 601u) * 0.8f + 0.5f);
    }
    snprintf(path, sizeof(path), "%s/noise2d.dat", argv[1]);
    f = fopen(path, "wb");
    if (!f) { fprintf(stderr, "cannot write %s\n", path); return 1; }
    fwrite(img, 1, (size_t)M * M * 4, f); fclose(f);
    printf("wrote noise3d.dat (%d^3 RG8) and noise2d.dat (%d^2 RGBA8)\n", N, M);
    return 0;
}
