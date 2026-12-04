package dev.s1mp1e.glass.hook;

import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.ServerListEntryNormal;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.util.ResourceLocation;
import org.lwjgl.opengl.GL11;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.WeakHashMap;

/**
 * Server list (26.3 {@code ServerEntryPingFadeMixin}, as on the Ornithe line): when a server's ping comes back, the parts
 * the result replaces — the MOTD lines, the player count / version, the ping bars and the favicon — fade in and rise
 * into place instead of swapping in one frame. The server name is left alone. The trigger is the entry's
 * {@code pingToServer} leaving vanilla's "pinging" value (-2, set when the ping is sent). {@code GlassExtrasTransformer}
 * splices {@link #begin} at the head of {@code ServerListEntryNormal.drawEntry} and routes its draws here (javap):
 * {@code FontRenderer.drawString} sites 1 and 2 (each MOTD line; the player count / version — site 0 is the name),
 * the first {@code Gui.drawModalRectWithCustomSizedTexture} (the ping bars) and every {@code drawTextureAt} (the favicon or
 * the unknown-server icon). Every routed draw takes the same eased alpha and a small offset that closes to 0.
 */
public final class GlassServerPing {

    private GlassServerPing() {}

    private static final float IN_S = 0.35f, RISE = 4f;
    /** Per server: {last ping seen, fade start (System.nanoTime), 0 = none}. */
    private static final WeakHashMap<ServerData, long[]> PINGS = new WeakHashMap<ServerData, long[]>();
    private static float a = 1f, dy = 0f;
    private static Field fServer;
    private static Method mDrawTextureAt;
    private static boolean resolved;

    /** Head of drawEntry: the fade for this entry. */
    public static void begin(ServerListEntryNormal entry) {
        a = 1f;
        dy = 0f;
        try {
            resolve();
            ServerData e = fServer == null ? null : (ServerData) fServer.get(entry);
            if (e == null) return;
            long now = System.nanoTime();
            long[] st = PINGS.get(e);
            if (st == null) {
                PINGS.put(e, new long[] { e.pingToServer, 0L });
                return;
            }
            if (st[0] == -2L && e.pingToServer != -2L) st[1] = now;   // the result arrived since the last frame
            st[0] = e.pingToServer;
            if (st[1] == 0L) return;
            float t = (now - st[1]) / 1.0e9f / IN_S;
            if (t >= 1f) {
                st[1] = 0L;
                return;
            }
            float k = 1f - t;
            float p = 1f - k * k * k;   // ease-out
            a = p;
            dy = (1f - p) * RISE;
        } catch (Throwable ignored) {
            a = 1f;
            dy = 0f;
        }
    }

    /** MOTD line / player count: {@code fr.drawString(s, x, y, color)} with the fade. */
    public static int text(FontRenderer fr, String s, int x, int y, int color) {
        if (a >= 0.999f) return fr.drawString(s, x, y, color);
        int base = (color >>> 24) == 0 ? 255 : (color >>> 24);
        int alpha = Math.round(base * a);
        if (alpha < 4) return x;   // the font treats an alpha under 4 as opaque: skip the nearly invisible start
        return fr.drawString(s, x, y + Math.round(dy), (alpha << 24) | (color & 0xFFFFFF));
    }

    /** The ping bars: {@code Gui.drawModalRectWithCustomSizedTexture(...)} with the fade. */
    public static void bars(int x, int y, float u, float v, int w, int h, float tw, float th) {
        if (a >= 0.999f) { Gui.drawModalRectWithCustomSizedTexture(x, y, u, v, w, h, tw, th); return; }
        if (a < 0.02f) return;
        boolean blend = GL11.glIsEnabled(GL11.GL_BLEND);
        GlStateManager.enableBlend();
        GlStateManager.tryBlendFuncSeparate(770, 771, 1, 0);
        GlStateManager.color(1f, 1f, 1f, a);
        Gui.drawModalRectWithCustomSizedTexture(x, y + Math.round(dy), u, v, w, h, tw, th);
        GlStateManager.color(1f, 1f, 1f, 1f);
        if (!blend) GlStateManager.disableBlend();
    }

    /** The favicon: {@code entry.drawTextureAt(x, y, tex)} (protected, so through reflection) with the fade. */
    public static void icon(ServerListEntryNormal entry, int x, int y, ResourceLocation tex) {
        try {
            resolve();
            if (mDrawTextureAt == null) return;
            if (a >= 0.999f) { mDrawTextureAt.invoke(entry, x, y, tex); return; }
            if (a < 0.02f) return;
            GlStateManager.color(1f, 1f, 1f, a);   // drawTextureAt blends with the current colour
            mDrawTextureAt.invoke(entry, x, y + Math.round(dy), tex);
            GlStateManager.color(1f, 1f, 1f, 1f);
        } catch (Throwable ignored) {
            GlStateManager.color(1f, 1f, 1f, 1f);
        }
    }

    private static void resolve() {
        if (resolved) return;
        resolved = true;
        for (String n : new String[] { "server", "field_148301_e" }) {
            try { fServer = ServerListEntryNormal.class.getDeclaredField(n); fServer.setAccessible(true); break; }
            catch (NoSuchFieldException ignored) {}
        }
        if (fServer == null) {   // any field of type ServerData
            for (Field f : ServerListEntryNormal.class.getDeclaredFields()) {
                if (f.getType() == ServerData.class) { f.setAccessible(true); fServer = f; break; }
            }
        }
        for (String n : new String[] { "drawTextureAt", "func_178012_a" }) {
            try {
                mDrawTextureAt = ServerListEntryNormal.class.getDeclaredMethod(n, int.class, int.class, ResourceLocation.class);
                mDrawTextureAt.setAccessible(true);
                break;
            } catch (NoSuchMethodException ignored) {}
        }
    }
}
