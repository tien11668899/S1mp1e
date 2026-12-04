package dev.s1mp1e.client.module;

import com.mojang.blaze3d.systems.RenderSystem;
import dev.s1mp1e.client.HudBounds;
import dev.s1mp1e.client.HudRenderer;
import dev.s1mp1e.client.Module;
import dev.s1mp1e.client.Setting;
import dev.s1mp1e.client.hud.HudText;
import dev.s1mp1e.client.hud.HudFade;
import dev.s1mp1e.glass.mixin.CooldownInstanceAccessor;
import dev.s1mp1e.glass.mixin.ItemCooldownsAccessor;
import dev.s1mp1e.glass.render.GlassProgram;
import dev.s1mp1e.glass.render.GlassRenderer;
import dev.s1mp1e.glass.render.GuiFlush;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.util.math.Matrix4f;
import net.minecraft.util.math.Vector4f;

/**
 * Item cooldowns (Lunar "Cooldowns"): each item on cooldown — ender pearl, chorus fruit, a shield knocked out by an axe,
 * goat horn — gets a round liquid-glass disc with its icon and a ring that empties clockwise from 12 o'clock as the
 * cooldown runs out (the attack ring's arc), with the seconds left under it. A new cooldown fades and scales in, a
 * finished one fades out where it is, and the others glide to their new place. By default the row sits centred under
 * the crosshair; drag it anywhere in the HUD editor (Reset puts it back under the crosshair).
 *
 * <p>Before 1.21.2 cooldowns are per item (shared cooldown groups came in 1.21.2). The glass disc goes through
 * {@link HudGlass}'s matrix-aware helpers, the arc through the immediate {@link GlassRenderer#arc} at the matrix's
 * absolute position, and the icon through the item renderer under RenderSystem's model-view stack (it takes no
 * MatrixStack in this version), so all three follow the row's glide and scale.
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
    public void renderHud(MatrixStack matrices) {
        MinecraftClient mc = MinecraftClient.getInstance();
        PlayerEntity p = mc.player;
        if (p == null) return;
        guiW = mc.getWindow().getScaledWidth();
        guiH = mc.getWindow().getScaledHeight();

        ItemCooldownsAccessor acc = (ItemCooldownsAccessor) p.getItemCooldownManager();
        float now = acc.s1mp1e$tickCount() + mc.getTickDelta();
        long ns = net.minecraft.util.Util.getMeasuringTimeNano();
        float dt = lastFrameNs == 0L ? 0F : Math.min(0.1F, (ns - lastFrameNs) / 1.0e9F);
        lastFrameNs = ns;
        float glide = 1F - (float) Math.exp(-dt / GLIDE_S);

        for (Row r : rows.values()) r.total = -1F;   // "not live" until this frame's map says otherwise
        for (Map.Entry<Item, ?> e : acc.s1mp1e$cooldowns().entrySet()) {
            CooldownInstanceAccessor inst = (CooldownInstanceAccessor) e.getValue();
            float left = inst.s1mp1e$endTime() - now;
            if (left <= 0F) continue;
            Row r = rows.get(e.getKey());
            if (r == null) {
                r = new Row(e.getKey());
                r.icon = e.getKey() == null ? ItemStack.EMPTY : new ItemStack(e.getKey());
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
        matrices.push();
        try {
            matrices.translate(hudX(), hudY(), 0F);
            matrices.scale(s, s, 1F);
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
                drawRing(mc, matrices, font, r, v, time);
            }
        } finally {
            HudFade.alpha = saved;
            matrices.pop();
        }
    }

    private void drawRing(MinecraftClient mc, MatrixStack matrices, TextRenderer font, Row r, float v, boolean time) {
        float cx = r.x + DISC * 0.5F, cy = DISC * 0.5F;
        float k = HudFade.SCALE_FROM + (1F - HudFade.SCALE_FROM) * HudFade.easeOut(v);
        float a = HudFade.alpha;
        matrices.push();
        try {
            matrices.translate(cx, cy, 0F);
            matrices.scale(k, k, 1F);
            matrices.translate(-cx, -cy, 0F);
            // the glass disc (both helpers take this matrix and the HUD fade themselves) with a whisper of dark scrim
            HudGlass.glassBoxCtx(matrices, r.x, 0F, r.x + DISC, DISC, 0.85F);
            HudGlass.roundFillCtx(matrices, r.x, 0F, r.x + DISC, DISC, DISC * 0.5F, (Math.round(255F * 0.85F * 0.14F) << 24) | 0x1C1C1E);
            if (!r.icon.isEmpty() && a > 0.35F) {
                // the item renderer draws under RenderSystem's model-view stack here: carry this matrix over
                MatrixStack mv = RenderSystem.getModelViewStack();
                mv.push();
                try {
                    mv.peek().getModel().multiply(matrices.peek().getModel());   // 1.17.1 Yarn: MatrixStack.multiplyPositionMatrix is unnamed
                    RenderSystem.applyModelViewMatrix();
                    mc.getItemRenderer().renderInGui(r.icon, Math.round(cx) - 8, Math.round(cy) - 8);
                } finally {
                    mv.pop();
                    RenderSystem.applyModelViewMatrix();
                }
            }
            int argb = ringColour.colorValue;
            int fill = (Math.round(((argb >>> 24) & 0xFF) * a) << 24) | (argb & 0xFFFFFF);
            float progress = r.total > 0F ? Math.max(0F, Math.min(1F, r.left / r.total)) : 0F;
            if (progress > 0F && (fill >>> 24) > 0 && GlassProgram.ensureReady() && GlassProgram.arcUsable()) {
                // the immediate arc doesn't follow the MatrixStack: place it at the matrix's absolute centre and scale
                Matrix4f m = matrices.peek().getModel();
                Vector4f c = new Vector4f(cx, cy, 0F, 1F);
                c.transform(m);
                Vector4f e = new Vector4f(cx + 1F, cy, 0F, 1F);
                e.transform(m);
                float sc = Math.abs(e.getX() - c.getX());
                GuiFlush.flush();
                RenderSystem.disableDepthTest();
                try {
                    GlassRenderer.arc(c.getX(), c.getY(), RING_R * sc, RING_W * sc, progress, fill);
                } finally {
                    RenderSystem.enableDepthTest();
                }
            }
            if (time) {
                String label = label(r.left / 20F);
                HudText.draw(matrices, label, cx - font.getWidth(label) * 0.5F, DISC + TEXT_GAP, 0xFFFFFFFF, true);
            }
        } finally {
            matrices.pop();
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
