package dev.s1mp1e.client;

import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;

/**
 * Per-server fair-play switches. Some features are allowed on most servers but forbidden by a server's own rules; they ask
 * here and switch themselves off there. Hypixel's allowed-modifications rules forbid, among others, showing the reach /
 * distance to players, other players' health, minimap waypoints and chat macros
 * (support.hypixel.net, "Hypixel Allowed Modifications").
 */
public final class ServerRules {
    private ServerRules() {
    }

    /** True while connected to Hypixel (any of its addresses). False in singleplayer and on any other server. */
    public static boolean onHypixel() {
        try {
            ServerData d = Minecraft.getInstance().getCurrentServer();
            if (d == null || d.ip == null) return false;
            String ip = d.ip.toLowerCase(Locale.ROOT);
            return ip.contains("hypixel.net") || ip.contains("hypixel.io");
        } catch (Throwable t) {
            return false;
        }
    }
}
