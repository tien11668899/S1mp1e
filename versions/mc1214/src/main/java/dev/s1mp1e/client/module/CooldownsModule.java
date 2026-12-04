package dev.s1mp1e.client.module;

import dev.s1mp1e.client.HudBounds;
import dev.s1mp1e.client.HudRenderer;
import dev.s1mp1e.client.Module;
import dev.s1mp1e.client.Setting;
import dev.s1mp1e.client.gui.HudText;
import dev.s1mp1e.client.hud.HudFade;
import dev.s1mp1e.glass.mixin.CooldownInstanceAccessor;
import dev.s1mp1e.glass.mixin.ItemCooldownsAccessor;
import com.mojang.blaze3d.systems.RenderSystem;
import dev.s1mp1e.glass.render.GlassProgram;
import dev.s1mp1e.glass.render.GlassRenderer;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.entity.player.ItemCooldownManager;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;
import org.joml.Matrix4f;

/**
 * Item cooldowns (Lunar "Cooldowns"): each item on cooldown — ender pearl, chorus fruit, a shield knocked out by an axe,
 * wind charge, goat horn — gets a round liquid-glass disc with its icon and a ring that empties clockwise from 12
 * o'clock as the cooldown runs out (the attack ring's arc), with the seconds left under it. A new cooldown fades and
 * scales in, a finished one fades out where it is, and the others glide to their new place. By default the row sits
 * centred under the crosshair; drag it anywhere in the HUD editor (Reset puts it back under the crosshair).
 *
 * <p>Yarn ports: the glass disc goes through {@link HudGlass}'s ctx-aware helpers and the arc through the immediate
 * {@link GlassRenderer#arc} at the ctx matrix's absolute position, so both follow the row's glide and scale.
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

    /** One cooldown group's ring: its icon, gliding slot and last-known time, so a finished one fades out in place. */
    private static final class Row {
        final Identifier group;
        ItemStack icon = ItemStack.EMPTY;
        float x;
        float left, total;
        Row(Identifier group) { this.group = group; }
    }

    /** Known rings in the order their cooldowns started, finished ones included while they fade. Render thread only. */
    private final LinkedHashMap<Identifier, Row> rows = new LinkedHashMap<>();
    private long lastFrameNs;

    public CooldownsModule() {
        super("Cooldowns", "HUD");
        this.enabled = true;
    }

    @Override
    public void renderHud(DrawContext ctx) {
        MinecraftClient mc = MinecraftClient.getInstance();
        PlayerEntity p = mc.player;
        if (p == null) return;
        guiW = ctx.getScaledWindowWidth();
        guiH = ctx.getScaledWindowHeight();

        ItemCooldownManager cds = p.getItemCooldownManager();
        ItemCooldownsAccessor acc = (ItemCooldownsAccessor) cds;
        float now = acc.s1mp1e$tickCount() + mc.getRenderTickCounter().getTickDelta(false);
        long ns = net.minecraft.util.Util.getMeasuringTimeNano();
        float dt = lastFrameNs == 0L ? 0F : Math.min(0.1F, (ns - lastFrameNs) / 1.0e9F);
        lastFrameNs = ns;
        float glide = 1F - (float) Math.exp(-dt / GLIDE_S);

        for (Row r : rows.values()) r.total = -1F;   // "not live" until this frame's map says otherwise
        for (Map.Entry<Identifier, ?> e : acc.s1mp1e$cooldowns().entrySet()) {
            CooldownInstanceAccessor inst = (CooldownInstanceAccessor) e.getValue();
            float left = inst.s1mp1e$endTime() - now;
            if (left <= 0F) continue;
            Row r = rows.get(e.getKey());
            if (r == null) {
                r = new Row(e.getKey());
                r.icon = icon(e.getKey(), p, cds);
                r.x = Float.NaN;
                rows.put(e.getKey(), r);
            }
            r.left = left;
            r.total = Math.max(1F, inst.s1mp1e$endTime() - inst.s1mp1e$startTime());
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
        ctx.getMatrices().push();
        try {
            ctx.getMatrices().translate(hudX(), hudY(), 0F);
            ctx.getMatrices().scale(s, s, 1F);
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
                drawRing(ctx, font, r, v, time);
            }
        } finally {
            HudFade.alpha = saved;
            ctx.getMatrices().pop();
        }
    }

    private void drawRing(DrawContext ctx, TextRenderer font, Row r, float v, boolean time) {
        float cx = r.x + DISC * 0.5F, cy = DISC * 0.5F;
        float k = HudFade.SCALE_FROM + (1F - HudFade.SCALE_FROM) * HudFade.easeOut(v);
        float a = HudFade.alpha;
        ctx.getMatrices().push();
        try {
            ctx.getMatrices().translate(cx, cy, 0F);
            ctx.getMatrices().scale(k, k, 1F);
            ctx.getMatrices().translate(-cx, -cy, 0F);
            // the glass disc (both helpers take this matrix and the HUD fade themselves) with a whisper of dark scrim
            HudGlass.glassBoxCtx(ctx, r.x, 0F, r.x + DISC, DISC, 0.85F);
            HudGlass.roundFillCtx(ctx, r.x, 0F, r.x + DISC, DISC, DISC * 0.5F, (Math.round(255F * 0.85F * 0.14F) << 24) | 0x1C1C1E);
            if (!r.icon.isEmpty() && a > 0.35F) ctx.drawItem(r.icon, Math.round(cx) - 8, Math.round(cy) - 8);
            int argb = ringColour.colorValue;
            int fill = (Math.round(((argb >>> 24) & 0xFF) * a) << 24) | (argb & 0xFFFFFF);
            float progress = r.total > 0F ? Math.max(0F, Math.min(1F, r.left / r.total)) : 0F;
            if (progress > 0F && (fill >>> 24) > 0 && GlassProgram.ensureReady() && GlassProgram.arcUsable()) {
                // the immediate arc doesn't follow the ctx matrix: place it at the matrix's absolute centre and scale
                Matrix4f m = ctx.getMatrices().peek().getPositionMatrix();
                float sc = Math.abs(m.m00());
                float acx = m.m00() * cx + m.m30(), acy = m.m11() * cy + m.m31();
                ctx.draw();   // flush: the arc lands on the icon
                RenderSystem.disableDepthTest();
                try {
                    GlassRenderer.arc(acx, acy, RING_R * sc, RING_W * sc, progress, fill);
                } finally {
                    RenderSystem.enableDepthTest();
                }
            }
            if (time) {
                String label = label(r.left / 20F);
                HudText.draw(ctx, label, cx - font.getWidth(label) * 0.5F, DISC + TEXT_GAP, 0xFFFFFFFF, true);
            }
        } finally {
            ctx.getMatrices().pop();
        }
    }

    /** Seconds left: one decimal under ten seconds ("1.2"), whole seconds above ("12"). */
    private static String label(float secs) {
        if (secs >= 10F) return Integer.toString((int) Math.ceil(secs));
        int tenths = Math.max(0, (int) Math.ceil(secs * 10F - 1e-3F));
        return (tenths / 10) + "." + (tenths % 10);
    }

    /** The item a cooldown group belongs to: the item of that id, else a stack of yours in that group (custom groups). */
    private static ItemStack icon(Identifier group, PlayerEntity p, ItemCooldownManager cds) {
        Item item = Registries.ITEM.get(group);
        if (item != null && item != Items.AIR) return new ItemStack(item);
        PlayerInventory inv = p.getInventory();
        for (int i = 0; i < inv.size(); i++) {
            ItemStack st = inv.getStack(i);
            if (!st.isEmpty() && group.equals(cds.getGroup(st))) return st.copyWithCount(1);
        }
        return ItemStack.EMPTY;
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
