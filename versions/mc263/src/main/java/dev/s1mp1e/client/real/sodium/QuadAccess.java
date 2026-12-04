package dev.s1mp1e.client.real.sodium;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import net.caffeinemc.mods.sodium.client.model.quad.ModelQuadView;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;

/**
 * 讀 Sodium 四邊形（{@link ModelQuadView}）的頂點，Sodium 0.9.2 和 0.9.3 都能用：0.9.3 把這個介面的方法全部改名成
 * {@code sodium$getX} 這樣（它也被混進原版的 BakedQuad，免得撞名），直接呼叫 {@code getX} 在 0.9.3 會 NoSuchMethodError
 * （2026-12-04 玩家按「全部更新」換成 0.9.3 後，一建到有水的區塊就崩潰）。兩個名字在載入時各找一次，存成 static final 的
 * MethodHandle（JIT 會內聯，和直接呼叫一樣快）；兩個都找不到（以後又改）時 {@link #OK} = false，呼叫的地方照原樣不合併。
 */
public final class QuadAccess {
    private QuadAccess() {
    }

    private static final MethodHandle X, Y, Z, U, V, SPRITE;
    /** 找到了全部的方法。 */
    public static final boolean OK;

    static {
        MethodHandles.Lookup l = MethodHandles.publicLookup();
        X = find(l, "getX", float.class, int.class);
        Y = find(l, "getY", float.class, int.class);
        Z = find(l, "getZ", float.class, int.class);
        U = find(l, "getTexU", float.class, int.class);
        V = find(l, "getTexV", float.class, int.class);
        SPRITE = find(l, "getSprite", TextureAtlasSprite.class);
        OK = X != null && Y != null && Z != null && U != null && V != null && SPRITE != null;
        if (!OK) System.out.println("[S1mp1e] Real: Sodium quad getters not found (water merge off)");
    }

    private static MethodHandle find(MethodHandles.Lookup l, String name, Class<?> ret, Class<?>... args) {
        MethodType t = MethodType.methodType(ret, args);
        for (String n : new String[] {"sodium$" + name, name}) {
            try {
                return l.findVirtual(ModelQuadView.class, n, t);
            } catch (NoSuchMethodException | IllegalAccessException ignored) {
            }
        }
        return null;
    }

    public static float x(ModelQuadView q, int i) {
        try {
            return (float) X.invokeExact(q, i);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static float y(ModelQuadView q, int i) {
        try {
            return (float) Y.invokeExact(q, i);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static float z(ModelQuadView q, int i) {
        try {
            return (float) Z.invokeExact(q, i);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static float u(ModelQuadView q, int i) {
        try {
            return (float) U.invokeExact(q, i);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static float v(ModelQuadView q, int i) {
        try {
            return (float) V.invokeExact(q, i);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    public static TextureAtlasSprite sprite(ModelQuadView q) {
        try {
            return (TextureAtlasSprite) SPRITE.invokeExact(q);
        } catch (Throwable t) {
            throw rethrow(t);
        }
    }

    private static RuntimeException rethrow(Throwable t) {
        if (t instanceof RuntimeException r) return r;
        if (t instanceof Error e) throw e;
        return new RuntimeException(t);
    }
}
