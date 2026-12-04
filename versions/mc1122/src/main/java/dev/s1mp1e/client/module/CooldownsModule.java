package dev.s1mp1e.client.module;

import dev.s1mp1e.client.HudBounds;
import dev.s1mp1e.client.HudRenderer;
import dev.s1mp1e.client.Module;
import dev.s1mp1e.client.Setting;
import dev.s1mp1e.client.hud.HudFade;
import dev.s1mp1e.client.hud.HudText;
import dev.s1mp1e.glass.render.GlassProgram;
import dev.s1mp1e.glass.render.GlassRenderer;
import dev.s1mp1e.glass.render.SceneCapture;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.RenderHelper;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.util.CooldownTracker;

/**
 * Item cooldowns (Lunar "Cooldowns"): each item on cooldown — ender pearl, chorus fruit, a shield knocked out by an axe
 * — gets a round liquid-glass disc with its icon and a ring that empties clockwise from 12 o'clock as the cooldown runs
 * out (the attack ring's arc), with the seconds left under it. A new cooldown fades and scales in, a finished one fades
 * out where it is, and the others glide to their new place. By default the row sits centred under the crosshair; drag
 * it anywhere in the HUD editor (Reset puts it back under the crosshair).
 *
 * <p>1.12.2: cooldowns are per item. The tracker's map and tick are read by reflection, found by type (its only
 * {@code Map} and only {@code int}), so the same code works under the MCP names in dev and the SRG names in the game; an
 * entry's two ticks are its two {@code int}s, the larger being the end. The row's glide and scale ride on the GL
 * model-view, which the glass disc, the arc, the item icon and the text all draw under.
 *
 * <p>Fair play: reads only your own {@code CooldownTracker}, the same data vanilla uses for the white sweep on hotbar
 * slots.
 */
public final class CooldownsModule extends Module implements HudBounds, HudRenderer {
    private static final int DISC = 26;
    private static final int CELL = DISC + 4;
    private static final float RING_R = 12F, RING_W = 1.5F;
    private static final int TEXT_GAP = 2;
    /** Time constant of a ring's glide to its new place. */
    private static final float GLIDE_S = 0.07F;

    /** -1: automatic, centred under the crosshair. */
    public final Setting posX = add(Setting.integer("X", -1, -1, 4000));
    public final Setting posY = add(Setting.integer("Y", -1, -1, 4000));
    public final Setting scale = add(Setting.number("Scale", 1.0D, 0.5D, 2.0D));
    public final Setting showTime = add(Setting.bool("Show time", true));
    public final Setting ringColour = add(Setting.color("Ring colour", 0xFFFFFFFF));
    public int lastW = DISC, lastH = DISC;
    private int guiW, guiH;

    /** One item's ring: its icon, gliding slot and last-known time, so a finished one fades out in place. */
    private static final class Row {
        final Item item;
        ItemStack icon = ItemStack.EMPTY;
        float x;
        float left, total;
        Row(Item item) { this.item = item; }
    }

    /** Known rings in the order their cooldowns started, finished ones included while they fade. Render thread only. */
    private final LinkedHashMap<Item, Row> rows = new LinkedHashMap<Item, Row>();
    private long lastFrameNs;

    // reflection, resolved once
    private static boolean resolved, broken;
    private static Field mapField, tickField;
    private static Class<?> entryClass;
    private static Field[] entryTicks;

    public CooldownsModule() {
        super("Cooldowns", "HUD");
        this.enabled = true;
    }

    @Override
    public void renderHud() {
        Minecraft mc = Minecraft.getMinecraft();
        EntityPlayer p = mc.player;
        if (p == null || broken) return;
        ScaledResolution sr = new ScaledResolution(mc);
        guiW = sr.getScaledWidth();
        guiH = sr.getScaledHeight();

        Map<?, ?> map;
        float now;
        try {
            CooldownTracker t = p.getCooldownTracker();
            if (!resolve()) return;
            map = (Map<?, ?>) mapField.get(t);
            now = tickField.getInt(t) + mc.getRenderPartialTicks();
        } catch (Throwable ex) {
            broken = true;   // the tracker's layout is not what we expect: leave cooldowns alone for the session
            System.out.println("[S1mp1e] cooldown rings disabled: " + ex);
            return;
        }
        long ns = System.nanoTime();
        float dt = lastFrameNs == 0L ? 0F : Math.min(0.1F, (ns - lastFrameNs) / 1.0e9F);
        lastFrameNs = ns;
        float glide = 1F - (float) Math.exp(-dt / GLIDE_S);

        for (Row r : rows.values()) r.total = -1F;   // "not live" until this frame's map says otherwise
        if (map != null) {
            for (Map.Entry<?, ?> e : map.entrySet()) {
                if (!(e.getKey() instanceof Item)) continue;
                int[] se = ticks(e.getValue());
                if (se == null) continue;
                float left = se[1] - now;
                if (left <= 0F) continue;
                Item item = (Item) e.getKey();
                Row r = rows.get(item);
                if (r == null) {
                    r = new Row(item);
                    r.icon = new ItemStack(item);
                    r.x = Float.NaN;
                    rows.put(item, r);
                }
                r.left = left;
                r.total = Math.max(1F, se[1] - se[0]);
            }
        }
        if (rows.isEmpty()) return;

        // live rings take consecutive slots in start order; a new one appears in its slot, the rest glide there
        int live = 0;
        for (Row r : rows.values()) {
            if (r.total < 0F) continue;
            float slot = live * CELL;
            r.x = Float.isNaN(r.x) ? slot : r.x + (slot - r.x) * glide;
            live++;
        }
        float s = (float) scale.doubleValue;
        boolean time = showTime.boolValue;
        FontRenderer font = mc.fontRenderer;
        if (live > 0) {
            lastW = Math.round((live * CELL - (CELL - DISC)) * s);
            lastH = Math.round((DISC + (time ? TEXT_GAP + font.FONT_HEIGHT : 0)) * s);
        }

        float saved = HudFade.alpha;
        GlStateManager.pushMatrix();
        try {
            GlStateManager.translate((float) hudX(), (float) hudY(), 0F);
            GlStateManager.scale(s, s, 1F);
            Iterator<Row> it = rows.values().iterator();
            while (it.hasNext()) {
                Row r = it.next();
                boolean on = r.total >= 0F;
                float v = HudFade.visibility(r, on, false);
                if (v <= 0.004F) {
                    if (!on) {
                        HudFade.forget(r);
                        it.remove();
                    }
                    continue;
                }
                HudFade.alpha = saved * v;
                drawRing(mc, font, r, v, time);
            }
        } finally {
            HudFade.alpha = saved;
            GlStateManager.popMatrix();
        }
    }

    private void drawRing(Minecraft mc, FontRenderer font, Row r, float v, boolean time) {
        float cx = r.x + DISC * 0.5F, cy = DISC * 0.5F;
        float k = HudFade.SCALE_FROM + (1F - HudFade.SCALE_FROM) * HudFade.easeOut(v);
        float a = HudFade.alpha;
        GlStateManager.pushMatrix();
        try {
            GlStateManager.translate(cx, cy, 0F);
            GlStateManager.scale(k, k, 1F);
            GlStateManager.translate(-cx, -cy, 0F);
            // the glass disc (drawn under the GL matrix, with the HUD fade) with a whisper of dark scrim
            if (SceneCapture.hasBackdrop() && GlassProgram.ensureReady() && GlassProgram.usable()) {
                GlassProgram.setShadowScale(mc.currentScreen != null ? 0f : 1f);
                GlassRenderer.glass(r.x, 0F, r.x + DISC, DISC, 6f, 0.9f, 0f, 0.85F * a, GlassRenderer.FROST_PANEL);
                GlassProgram.setShadowScale(1f);
            } else {
                HudGlass.roundFillF(r.x, 0F, r.x + DISC, DISC, DISC * 0.5F, (0x88 << 24) | 0x101014);
            }
            HudGlass.roundFillF(r.x, 0F, r.x + DISC, DISC, DISC * 0.5F, (Math.round(255F * 0.85F * 0.14F) << 24) | 0x1C1C1E);
            if (!r.icon.isEmpty() && a > 0.35F) {
                // reset the colour cache (a bare color(1,1,1,1) no-ops when it already reads white), light the item
                GlStateManager.color(0f, 0f, 0f, 0f);
                GlStateManager.color(1f, 1f, 1f, 1f);
                RenderHelper.enableGUIStandardItemLighting();
                GlStateManager.enableRescaleNormal();
                try {
                    mc.getRenderItem().renderItemAndEffectIntoGUI(r.icon, Math.round(cx) - 8, Math.round(cy) - 8);
                } finally {
                    GlStateManager.disableRescaleNormal();
                    RenderHelper.disableStandardItemLighting();
                }
                GlStateManager.color(0f, 0f, 0f, 0f);
                GlStateManager.color(1f, 1f, 1f, 1f);
                GlStateManager.enableAlpha();
                GlStateManager.enableBlend();
            }
            int argb = ringColour.colorValue;
            int fill = (Math.round(((argb >>> 24) & 0xFF) * a) << 24) | (argb & 0xFFFFFF);
            float progress = r.total > 0F ? Math.max(0F, Math.min(1F, r.left / r.total)) : 0F;
            if (progress > 0F && (fill >>> 24) > 0 && GlassProgram.ensureReady() && GlassProgram.arcUsable()) {
                GlStateManager.disableDepth();
                try {
                    GlassRenderer.arc(cx, cy, RING_R, RING_W, progress, fill);   // under the GL matrix like the disc
                } finally {
                    GlStateManager.enableDepth();
                }
            }
            if (time) {
                String label = label(r.left / 20F);
                HudText.draw(label, cx - font.getStringWidth(label) * 0.5F, DISC + TEXT_GAP, 0xFFFFFFFF, true);
            }
        } finally {
            GlStateManager.popMatrix();
        }
    }

    /** Finds the tracker's map (its only Map field) and tick (its only instance int) once. */
    private static boolean resolve() throws Exception {
        if (resolved) return mapField != null && tickField != null;
        resolved = true;
        for (Field f : CooldownTracker.class.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            if (Map.class.isAssignableFrom(f.getType())) mapField = f;
            else if (f.getType() == int.class) tickField = f;
        }
        if (mapField == null || tickField == null) throw new IllegalStateException("CooldownTracker layout");
        mapField.setAccessible(true);
        tickField.setAccessible(true);
        return true;
    }

    /** An entry's {start, end} ticks: its two instance ints, the larger being the end; null when unreadable. */
    private static int[] ticks(Object entry) {
        if (entry == null) return null;
        try {
            if (entry.getClass() != entryClass) {
                List<Field> ints = new ArrayList<Field>();
                for (Field f : entry.getClass().getDeclaredFields()) {
                    if (!Modifier.isStatic(f.getModifiers()) && f.getType() == int.class) {
                        f.setAccessible(true);
                        ints.add(f);
                    }
                }
                if (ints.size() != 2) return null;
                entryTicks = ints.toArray(new Field[2]);
                entryClass = entry.getClass();
            }
            int t0 = entryTicks[0].getInt(entry), t1 = entryTicks[1].getInt(entry);
            return new int[] { Math.min(t0, t1), Math.max(t0, t1) };
        } catch (Throwable t) {
            return null;
        }
    }

    /** Seconds left: one decimal under ten seconds ("1.2"), whole seconds above ("12"). */
    private static String label(float secs) {
        if (secs >= 10F) return Integer.toString((int) Math.ceil(secs));
        int tenths = Math.max(0, (int) Math.ceil(secs * 10F - 1e-3F));
        return (tenths / 10) + "." + (tenths % 10);
    }

    // ---- HudBounds ----
    public int hudX() { return posX.intValue >= 0 ? posX.intValue : Math.max(0, (guiW - hudW()) / 2); }
    public int hudY() { return posY.intValue >= 0 ? posY.intValue : guiH / 2 + 24; }
    public void hudSetPos(int x, int y) { posX.setInt(x); posY.setInt(y); }
    public int hudW() { return lastW > 0 ? lastW : DISC; }
    public int hudH() { return lastH > 0 ? lastH : DISC; }
    public void hudResetPos() { posX.reset(); posY.reset(); }
    public String hudLabel() { return name; }
}
