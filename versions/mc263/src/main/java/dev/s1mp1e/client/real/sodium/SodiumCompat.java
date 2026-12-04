package dev.s1mp1e.client.real.sodium;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;

/**
 * 裝的是哪一版 Sodium 的差異（沒有用到 Sodium 的型別，沒裝 Sodium 時也能載入）。
 * <p>
 * {@link #CAMERA_OFFSET}：Sodium 0.9.3 起，地形的 push constant {@code u_RegionOffset} 只到相機所在的整數格，相機在格子裡的
 * 小數位移另外放在 u_Globals 的 {@code u_CameraOffset}，頂點著色器要自己減（0.9.2 的 u_RegionOffset 已經減掉了）。我們的地形
 * 著色器（terrain.vsh、tmesh.vsh）直接 include Sodium 的 globals.glsl，所以照「裝著的那一版 globals.glsl 有沒有宣告
 * u_CameraOffset」決定要不要減（#define SODIUM_CAMERA_OFFSET）——不減的話整片地形偏移最多一格、跟著相機的小數位置抖。
 */
public final class SodiumCompat {
    private SodiumCompat() {
    }

    public static final boolean CAMERA_OFFSET = detectCameraOffset();

    private static boolean detectCameraOffset() {
        boolean r = false;
        String how = "none";
        try {
            Optional<ModContainer> c = FabricLoader.getInstance().getModContainer("sodium");
            if (c.isPresent()) {
                Optional<Path> p = c.get().findPath("assets/sodium/shaders/include/globals.glsl");
                if (p.isPresent()) {
                    r = Files.readString(p.get()).contains("u_CameraOffset");
                    how = "globals.glsl";
                } else {
                    r = classExists("net.caffeinemc.mods.sodium.client.render.chunk.ShaderChunkRenderer$ShaderCompilationParameters");
                    how = "class";
                }
                System.out.println("[S1mp1e] Real: Sodium " + c.get().getMetadata().getVersion().getFriendlyString()
                        + " camera offset uniform " + (r ? "yes" : "no") + " (" + how + ")");
            }
        } catch (Throwable t) {
            r = classExists("net.caffeinemc.mods.sodium.client.render.chunk.ShaderChunkRenderer$ShaderCompilationParameters");
            System.out.println("[S1mp1e] Real: Sodium camera offset check failed (" + t + "), class fallback " + r);
        }
        return r;
    }

    private static boolean classExists(String name) {
        try {
            Class.forName(name, false, SodiumCompat.class.getClassLoader());
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
