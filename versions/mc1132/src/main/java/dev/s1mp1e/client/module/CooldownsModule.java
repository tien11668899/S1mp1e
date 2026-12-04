package dev.s1mp1e.client.module;

import com.mojang.blaze3d.platform.GlStateManager;
import dev.s1mp1e.client.HudBounds;
import dev.s1mp1e.client.HudRenderer;
import dev.s1mp1e.client.Module;
import dev.s1mp1e.client.Setting;
import dev.s1mp1e.client.gui.GlassWidgets;
import dev.s1mp1e.client.hud.HudFade;
import dev.s1mp1e.client.hud.HudText;
import dev.s1mp1e.glass.mixin.CooldownInstanceAccessor;
import dev.s1mp1e.glass.mixin.ItemCooldownsAccessor;
import dev.s1mp1e.glass.compat.Mc1132;
import dev.s1mp1e.glass.render.GlassProgram;
import dev.s1mp1e.glass.render.GlassRenderer;
import dev.s1mp1e.glass.render.GuiFlush;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.render.DiffuseLighting;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;

/**
 * Item cooldowns (Lunar "Cooldowns"): each item on cooldown — ender pearl, chorus fruit, a shield knocked out by an axe
 * — gets a round liquid-glass disc with its icon and a ring that empties clockwise from 12 o'clock as the cooldown runs
 * out (the attack ring's arc), with the seconds left under it. A new cooldown fades and scales in, a finished one fades
 * out where it is, and the others glide to their new place. By default the row sits centred under the crosshair; drag
 * it anywhere in the HUD editor (Reset puts it back under the crosshair).
 *
 * <p>1.13.2: cooldowns are per item (shared cooldown groups came in 1.21.2). The HUD has no MatrixStack, so the row's
 * glide and scale ride on the GL model-view, which the glass disc, the arc, the item icon and the text all draw under.
 *
 * <p>Fair play: reads only your own {@code ItemCooldownManager}, the same data vanilla uses for the white sweep on
 * hotbar slots.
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
    private final LinkedHashMap<Item, Row> rows = new LinkedHashMap<>();
    private long lastFrameNs;

    public CooldownsModule() {
        super("Cooldowns", "HUD");
        this.enabled = true;
    }

    @Override
    public void renderHud() {
        MinecraftClient mc = MinecraftClient.getInstance();
        PlayerEntity p = mc.player;
        if (p == null) return;
        guiW = Mc1132.scaledW();
        guiH = Mc1132.scaledH();

        ItemCooldownsAccessor acc = (ItemCooldownsAccessor) p.getItemCooldownManager();
        float now = acc.s1mp1e$tickCount() + mc.method_12143();
        long ns = System.nanoTime();
        float dt = lastFrameNs == 0L ? 0F : Math.min(0.1F, (ns - lastFrameNs) / 1.0e9F);
        lastFrameNs = ns;
        float glide = 1F - (float) Math.exp(-dt / GLIDE_S);

        for (Row r : rows.values()) r.total = -1F;   // "not live" until this frame's map says otherwise
        for (Map.Entry<Item, ?> e : acc.s1mp1e$cooldowns().entrySet()) {
            CooldownInstanceAccessor inst = (CooldownInstanceAccessor) e.getValue();
            // the entry's two ticks are unnamed here: the end is the larger
            int start = Math.min(inst.s1mp1e$tickA(), inst.s1mp1e$tickB()), end = Math.max(inst.s1mp1e$tickA(), inst.s1mp1e$tickB());
            float left = end - now;
            if (left <= 0F) continue;
            Row r = rows.get(e.getKey());
            if (r == null) {
                r = new Row(e.getKey());
                r.icon = e.getKey() == null ? ItemStack.EMPTY : new ItemStack(e.getKey());
                r.x = Float.NaN;
                rows.put(e.getKey(), r);
            }
            r.left = left;
            r.total = Math.max(1F, end - start);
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
        TextRenderer font = mc.textRenderer;
        if (live > 0) {
            lastW = Math.round((live * CELL - (CELL - DISC)) * s);
            lastH = Math.round((DISC + (time ? TEXT_GAP + font.fontHeight : 0)) * s);
        }

        float saved = HudFade.alpha;
        GlStateManager.pushMatrix();
        try {
            GlStateManager.translate(hudX(), hudY(), 0F);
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

    private void drawRing(MinecraftClient mc, TextRenderer font, Row r, float v, boolean time) {
        float cx = r.x + DISC * 0.5F, cy = DISC * 0.5F;
        float k = HudFade.SCALE_FROM + (1F - HudFade.SCALE_FROM) * HudFade.easeOut(v);
        float a = HudFade.alpha;
        GlStateManager.pushMatrix();
        try {
            GlStateManager.translate(cx, cy, 0F);
            GlStateManager.scale(k, k, 1F);
            GlStateManager.translate(-cx, -cy, 0F);
            // the glass disc (drawn under the GL matrix, with the HUD fade) with a whisper of dark scrim
            HudGlass.glassBoxCtx(r.x, 0F, r.x + DISC, DISC, 0.85F);
            HudGlass.roundFillCtx(r.x, 0F, r.x + DISC, DISC, DISC * 0.5F, (Math.round(255F * 0.85F * 0.14F) << 24) | 0x1C1C1E);
            if (!r.icon.isEmpty() && a > 0.35F) {
                // renderGuiItem manages its own GL state; light it for items, then restore what the glass needs
                GlassWidgets.resetColorCache();
                GlStateManager.enableRescaleNormal();
                DiffuseLighting.enable();
                try {
                    Mc1132.itemRenderer().method_19376(r.icon, Math.round(cx) - 8, Math.round(cy) - 8);   // renderGuiItem
                } finally {
                    DiffuseLighting.disable();
                    GlStateManager.disableRescaleNormal();
                }
                GlassWidgets.resetColorCache();
                GlStateManager.enableAlphaTest();
                GlStateManager.enableBlend();
            }
            int argb = ringColour.colorValue;
            int fill = (Math.round(((argb >>> 24) & 0xFF) * a) << 24) | (argb & 0xFFFFFF);
            float progress = r.total > 0F ? Math.max(0F, Math.min(1F, r.left / r.total)) : 0F;
            if (progress > 0F && (fill >>> 24) > 0 && GlassProgram.ensureReady() && GlassProgram.arcUsable()) {
                GuiFlush.flush();
                GlStateManager.disableDepthTest();
                try {
                    GlassRenderer.arc(cx, cy, RING_R, RING_W, progress, fill);   // under the GL matrix like the disc
                } finally {
                    GlStateManager.enableDepthTest();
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
