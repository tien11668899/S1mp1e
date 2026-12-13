package dev.s1mp1e.client.real;

import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.joml.Matrix4fc;
import org.joml.Vector3f;

/**
 * S1mp1e Real — 閃電的形狀。原版的閃電是四層粗細半格到一格的方柱（遠看像一條發光的管子）；真的放電通道只有幾公分寬，
 * 從雲底到地面彎彎曲曲，兩旁是往下斜的細枝。這裡用中點位移做一條主幹和十幾條枝（枝上再分一兩條小枝），每段是一片永遠面向鏡頭的細帶
 * （中間亮、兩邊淡到零），顏色、疊加方式、明滅照原版的閃電（RenderTypes.lightning，著色器 lightning.fsh 換成 HDR 亮度）；
 * 周圍的光暈交給泛光。同一道閃電每一幀用同一個種子算，原版明滅時會換種子。
 */
public final class RealLightning {
    private RealLightning() {
    }

    private static final float CLOUD_BASE = 290.0F;   // 雲底（noise.glsl 的 CLOUD_BOTTOM 再高一點，頂端沒進雲裡）

    private record Path(float[] p, float a0, float a1, float width) {
    }

    private static long cachedSeed;
    private static float cachedTop;
    private static List<Path> cached;

    /** 主幹與枝（相對閃電實體的座標：地面 0，往上到 top）。 */
    private static List<Path> build(long seed, float top) {
        if (cached != null && cachedSeed == seed && cachedTop == top) return cached;
        Random r = new Random(seed * 0x9E3779B97F4A7C15L + 17L);
        List<Path> out = new ArrayList<>();
        float lean = top * 0.16F;
        float[] main = wander(r, (r.nextFloat() * 2 - 1) * lean, top, (r.nextFloat() * 2 - 1) * lean, 0.0F, 0.0F, 0.0F, 7, 0.11F);
        out.add(new Path(main, 1.0F, 1.0F, 0.10F));
        int n = main.length / 3;
        int branches = 9 + r.nextInt(7);
        for (int b = 0; b < branches; b++) {
            int i = (int) (n * (0.04F + 0.70F * r.nextFloat()));
            float len = top * (0.10F + 0.26F * r.nextFloat());
            branch(r, out, main, i, len, 0.34F + 0.30F * r.nextFloat(), 0.06F, 1);
        }
        cachedSeed = seed;
        cachedTop = top;
        cached = out;
        return out;
    }

    private static void branch(Random r, List<Path> out, float[] from, int i, float len, float a, float width, int depth) {
        float sx = from[i * 3], sy = from[i * 3 + 1], sz = from[i * 3 + 2];
        if (sy < len * 0.25F) return;
        double ang = r.nextDouble() * Math.PI * 2.0, down = 0.35 + 0.75 * r.nextDouble();   // 離垂直多斜
        float ex = sx + (float) (Math.cos(ang) * Math.sin(down)) * len, ez = sz + (float) (Math.sin(ang) * Math.sin(down)) * len;
        float ey = Math.max(sy - (float) Math.cos(down) * len, 2.0F);
        float[] p = wander(r, sx, sy, sz, ex, ey, ez, 5, 0.13F);
        out.add(new Path(p, a, a * 0.12F, width));
        if (depth < 2) {
            int kids = r.nextInt(3);
            for (int k = 0; k < kids; k++) branch(r, out, p, 6 + r.nextInt(18), len * (0.3F + 0.3F * r.nextFloat()), a * 0.6F, width * 0.8F, depth + 1);
        }
    }

    /** 中點位移：2^levels 段的折線。 */
    private static float[] wander(Random r, float ax, float ay, float az, float bx, float by, float bz, int levels, float rough) {
        int n = (1 << levels) + 1;
        float[] p = new float[n * 3];
        p[0] = ax;
        p[1] = ay;
        p[2] = az;
        int last = (n - 1) * 3;
        p[last] = bx;
        p[last + 1] = by;
        p[last + 2] = bz;
        float len = (float) Math.sqrt((ax - bx) * (ax - bx) + (ay - by) * (ay - by) + (az - bz) * (az - bz));
        float amp = len * rough;
        for (int step = n - 1; step > 1; step >>= 1, amp *= 0.54F) {
            int half = step >> 1;
            for (int i = half; i < n; i += step) {
                int a = (i - half) * 3, b = (i + half) * 3, m = i * 3;
                p[m] = (p[a] + p[b]) * 0.5F + (r.nextFloat() * 2 - 1) * amp;
                p[m + 1] = (p[a + 1] + p[b + 1]) * 0.5F + (r.nextFloat() * 2 - 1) * amp * 0.25F;
                p[m + 2] = (p[a + 2] + p[b + 2]) * 0.5F + (r.nextFloat() * 2 - 1) * amp;
            }
        }
        return p;
    }

    /** worldY：閃電實體的世界高度；pose 把實體座標換成以鏡頭為原點。pixelAngle：一個像素的張角。 */
    public static void emit(Matrix4fc pose, VertexConsumer buf, long seed, float worldY, float pixelAngle) {
        float top = Math.max(90.0F, CLOUD_BASE - worldY);
        Vector3f a = new Vector3f(), b = new Vector3f(), d = new Vector3f(), s0 = new Vector3f(), s1 = new Vector3f();
        for (Path path : build(seed, top)) {
            float[] p = path.p;
            int n = p.length / 3;
            for (int i = 0; i + 1 < n; i++) {
                a.set(p[i * 3], p[i * 3 + 1], p[i * 3 + 2]);
                b.set(p[i * 3 + 3], p[i * 3 + 4], p[i * 3 + 5]);
                pose.transformPosition(a);
                pose.transformPosition(b);
                if (i == 0) side(a, b, d, a, path.width, pixelAngle, s0);
                else s0.set(s1);
                side(a, b, d, b, path.width, pixelAngle, s1);
                if (s1.dot(s0) < 0.0F) s1.negate();
                float t0 = i / (float) (n - 1), t1 = (i + 1) / (float) (n - 1);
                float c0 = path.a0 + (path.a1 - path.a0) * t0, c1 = path.a0 + (path.a1 - path.a0) * t1;
                quad(buf, a, b, s0, s1, 1.0F, c0, c1);
                quad(buf, a, b, s0, s1, -1.0F, c0, c1);
            }
        }
    }

    /** 垂直於這一段和視線的方向 × 半寬（至少一個像素多）。 */
    private static void side(Vector3f a, Vector3f b, Vector3f d, Vector3f at, float width, float pixelAngle, Vector3f out) {
        b.sub(a, d);
        d.cross(at, out);
        float l = out.length();
        float w = Math.max(width, at.length() * pixelAngle * 1.1F);
        if (l < 1.0E-4F) out.set(w, 0.0F, 0.0F);
        else out.mul(w / l);
    }

    /** 中心線到一邊的一片（中間不透明、邊緣 0），兩種繞向各一次（管線有背面剔除，永遠看得到其中一面）。 */
    private static void quad(VertexConsumer buf, Vector3f a, Vector3f b, Vector3f s0, Vector3f s1, float sign, float c0, float c1) {
        float ax = a.x + s0.x * sign, ay = a.y + s0.y * sign, az = a.z + s0.z * sign;
        float bx = b.x + s1.x * sign, by = b.y + s1.y * sign, bz = b.z + s1.z * sign;
        vertex(buf, a.x, a.y, a.z, c0);
        vertex(buf, b.x, b.y, b.z, c1);
        vertex(buf, bx, by, bz, 0.0F);
        vertex(buf, ax, ay, az, 0.0F);
        vertex(buf, ax, ay, az, 0.0F);
        vertex(buf, bx, by, bz, 0.0F);
        vertex(buf, b.x, b.y, b.z, c1);
        vertex(buf, a.x, a.y, a.z, c0);
    }

    private static void vertex(VertexConsumer buf, float x, float y, float z, float alpha) {
        buf.addVertex(x, y, z).setColor(0.90F, 0.92F, 1.0F, alpha);
    }
}
