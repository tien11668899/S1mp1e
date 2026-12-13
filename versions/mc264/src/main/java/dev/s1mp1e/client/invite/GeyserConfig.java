package dev.s1mp1e.client.invite;

import net.fabricmc.loader.api.FabricLoader;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Geyser 的設定檔（只用 Java 和 Fabric Loader，沒有任何 Minecraft 類別：preLaunch 也能安全地叫）。
 *
 * <p>有 Floodgate 時，Geyser 的 {@code java.auth-type} 要是 floodgate：基岩版玩家用 Xbox 帳號就能進來，不需要 Java 版帳號
 * （Geyser 預設 online、不會自己換）。Geyser 在遊戲開始時寫設定檔：在 preLaunch 和每次開放世界之前改，只動那一行。
 */
public final class GeyserConfig {
    private GeyserConfig() {
    }

    public static void ensureFloodgateAuth() {
        try {
            FabricLoader fl = FabricLoader.getInstance();
            if (!fl.isModLoaded("geyser-fabric") || !fl.isModLoaded("floodgate")) return;
            Path p = fl.getConfigDir().resolve("Geyser-Fabric").resolve("config.yml");
            if (!Files.isRegularFile(p)) return;
            String s = Files.readString(p, StandardCharsets.UTF_8);
            // 「  auth-type: online」那一行（行尾可能有 \r）：換成 floodgate，縮排和換行照舊
            String t = s.replaceFirst("(?m)^([ \\t]+auth-type:[ \\t]*)(?:online|offline)([ \\t]*\\r?)$", "$1floodgate$2");
            if (!t.equals(s)) {
                Files.writeString(p, t, StandardCharsets.UTF_8);
                System.out.println("[S1mp1e] invite: Geyser auth-type set to floodgate");
            }
        } catch (Throwable t) {
            System.out.println("[S1mp1e] invite: could not update Geyser's config: " + t);
        }
    }
}
