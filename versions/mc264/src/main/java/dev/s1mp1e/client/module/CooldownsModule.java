package dev.s1mp1e.client.module;

import com.seagull.liquidglass.client.render.GlassRing;
import dev.s1mp1e.client.HudBounds;
import dev.s1mp1e.client.HudRenderer;
import dev.s1mp1e.client.Module;
import dev.s1mp1e.client.S1mp1eHudCtx;
import dev.s1mp1e.client.Setting;
import dev.s1mp1e.client.gui.GlassWidgets;
import dev.s1mp1e.client.hud.HudFade;
import dev.s1mp1e.client.hud.HudText;
import dev.s1mp1e.client.mixin.CooldownInstanceAccessor;
import dev.s1mp1e.client.mixin.ItemCooldownsAccessor;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemCooldowns;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Item cooldowns (Lunar "Cooldowns"): each item on cooldown — ender pearl, chorus fruit, a shield knocked out by an axe,
 * wind charge, goat horn — gets a round liquid-glass disc with its icon and a ring that empties clockwise from 12
 * o'clock as the cooldown runs out (the attack ring's arc), with the seconds left under it. A new cooldown fades and
 * scales in, a finished one fades out where it is, and the others glide to their new place. By default the row sits
 * centred under the crosshair; drag it anywhere in the HUD editor (Reset puts it back under the crosshair).
 *
 * <p>Fair play: reads only your own {@code ItemCooldowns}, the same data vanilla uses for the white sweep on hotbar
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

    /** One cooldown group's ring: its icon, gliding slot and last-known time, so a finished one fades out in place. */
    private static final class Row {
        final Identifier group;
        ItemStack icon = ItemStack.EMPTY;
        float x;
        float vx;                                  // glide velocity (iOS default spring)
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
    public void renderHud(S1mp1eHudCtx c) {
        Minecraft mc = Minecraft.getInstance();
        Player p = mc.player;
        if (p == null) return;
        GuiGraphicsExtractor g = c.g();
        guiW = g.guiWidth();
        guiH = g.guiHeight();

        ItemCooldowns cds = p.getCooldowns();
        ItemCooldownsAccessor acc = (ItemCooldownsAccessor) cds;
        float now = acc.s1mp1e$tickCount() + c.delta().getGameTimeDeltaPartialTick(false);
        long ns = net.minecraft.util.Util.getNanos();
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
            if (Float.isNaN(r.x)) { r.x = slot; r.vx = 0F; } else { float[] xv = com.seagull.liquidglass.client.animation.Ios.follow(r.x, r.vx, slot, com.seagull.liquidglass.client.animation.Ios.DEFAULT, dt); r.x = xv[0]; r.vx = xv[1]; }   // iOS default spring
            live++;
        }
        float s = (float) scale.doubleValue;
        boolean time = showTime.boolValue;
        Font font = c.font();
        if (live > 0) {
            lastW = Math.round((live * CELL - (CELL - DISC)) * s);
            lastH = Math.round((DISC + (time ? TEXT_GAP + font.lineHeight : 0)) * s);
        }

        float saved = HudFade.alpha;
        g.pose().pushMatrix();
        try {
            g.pose().translate(hudX(), hudY());
            g.pose().scale(s, s);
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
                drawRing(g, font, r, v, time);
            }
        } finally {
            HudFade.alpha = saved;
            g.pose().popMatrix();
        }
    }

    private void drawRing(GuiGraphicsExtractor g, Font font, Row r, float v, boolean time) {
        float cx = r.x + DISC * 0.5F, cy = DISC * 0.5F;
        float k = HudFade.SCALE_FROM + (1F - HudFade.SCALE_FROM) * HudFade.easeOut(v);
        float a = HudFade.alpha;
        g.pose().pushMatrix();
        try {
            g.pose().translate(cx, cy);
            g.pose().scale(k, k);
            g.pose().translate(-cx, -cy);
            GlassWidgets.panel(g, r.x, 0F, r.x + DISC, DISC, 0.85F * a, DISC * 0.5F, 0.14F);
            if (!r.icon.isEmpty() && a > 0.35F) g.item(r.icon, Math.round(cx) - 8, Math.round(cy) - 8);
            int argb = ringColour.colorValue;
            int fill = (Math.round(((argb >>> 24) & 0xFF) * a) << 24) | (argb & 0xFFFFFF);
            float progress = r.total > 0F ? Math.max(0F, Math.min(1F, r.left / r.total)) : 0F;
            if (progress > 0F) GlassRing.arc(g, cx, cy, RING_R, RING_W, progress, fill);
            if (time) {
                String label = label(r.left / 20F);
                HudText.draw(g, label, cx - font.width(label) * 0.5F, DISC + TEXT_GAP, 0xFFFFFFFF, true);
            }
        } finally {
            g.pose().popMatrix();
        }
    }

    /** Seconds left: one decimal under ten seconds ("1.2"), whole seconds above ("12"). */
    private static String label(float secs) {
        if (secs >= 10F) return Integer.toString((int) Math.ceil(secs));
        int tenths = Math.max(0, (int) Math.ceil(secs * 10F - 1e-3F));
        return (tenths / 10) + "." + (tenths % 10);
    }

    /** The item a cooldown group belongs to: the item of that id, else a stack of yours in that group (custom groups). */
    private static ItemStack icon(Identifier group, Player p, ItemCooldowns cds) {
        Item item = BuiltInRegistries.ITEM.getValue(group);
        if (item != null && item != Items.AIR) return new ItemStack(item);
        Inventory inv = p.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && group.equals(cds.getCooldownGroup(st))) return st.copyWithCount(1);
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
