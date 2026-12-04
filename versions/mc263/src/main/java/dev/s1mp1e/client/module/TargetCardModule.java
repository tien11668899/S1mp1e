package dev.s1mp1e.client.module;

import com.seagull.liquidglass.client.render.GlassCorners;
import dev.s1mp1e.client.HudBounds;
import dev.s1mp1e.client.HudRenderer;
import dev.s1mp1e.client.Module;
import dev.s1mp1e.client.S1mp1eHudCtx;
import dev.s1mp1e.client.Setting;
import dev.s1mp1e.client.gui.GlassWidgets;
import dev.s1mp1e.client.hud.HudFade;
import dev.s1mp1e.client.hud.HudText;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.PlayerFaceExtractor;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.player.PlayerSkin;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SpawnEggItem;
import net.minecraft.world.level.block.CocoaBlock;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.NetherWartBlock;
import net.minecraft.world.level.block.StemBlock;
import net.minecraft.world.level.block.SweetBerryBushBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;

/**
 * Target card (Jade / WTHIT style): what the crosshair is on, in a small liquid-glass card at the top of the screen —
 * the block or creature with its icon and name, then one line of what matters about it:
 * <ul>
 *   <li>a block that needs a tool: whether what you hold will drop it ("需要 鎬" in red, "可以採集" in green), else
 *       which tool mines it;</li>
 *   <li>a crop, nether wart, cocoa, sweet berry bush or stem: how grown it is, with a thin bar ("已成熟" when ripe);</li>
 *   <li>a creature: its health in hearts (2 points a heart), with a thin bar that drains toward the right;</li>
 *   <li>another player: their face (skin and hat layer) and their name, then their health.</li>
 * </ul>
 * Bars run along the card's bottom like the option sliders' track (2.5 px, round ends). The card fades and scales in,
 * its width and bar glide as the content changes, and it fades out when the crosshair
 * leaves; a player stays on the card for 3 s after it (health still live; blocks under the crosshair do not take over).
 *
 * <p>Only what is under the crosshair. Another player's health is its own switch, on by default, on every server.
 */
public final class TargetCardModule extends Module implements HudBounds, HudRenderer {
    private static final int PAD = 6, ICON = 16, GAP = 6, LINE = 10;
    /**
     * The bar is the option sliders' track (VanillaSliderSkin): 2.5 px with round ends, its centre 5.5 px above the
     * card's bottom, 3.5 px in from the sides, under a body that ends 8 px above the bottom.
     */
    private static final float TRACK_HALF = 1.25F, TRACK_INSET = 3.5F, TRACK_UP = 5.5F, BAR_BELOW = 8F;
    /** Time constant of the width glide. */
    private static final float GLIDE_S = 0.07F;
    /** Time constant of the bar glide (health falling or rising). */
    private static final float BAR_S = 0.12F;
    /** How long a player's card stays after the crosshair leaves them (then it fades). */
    private static final long HOLD_NS = 3_000_000_000L;
    private static final int WHITE = 0xFFFFFFFF, MUTED = 0xC8FFFFFF, GOOD = 0xFF7CE38B, BAD = 0xFFFF6B6B,
            HEALTH = 0xFFFF5A5F, GROWTH = 0xFF7CE38B, TRACK = 0x4DFFFFFF;   // track: 30 % white, as the sliders'

    /** -1: automatic, centred at the top of the screen. */
    public final Setting posX = add(Setting.integer("X", -1, -1, 4000));
    public final Setting posY = add(Setting.integer("Y", -1, -1, 4000));
    public final Setting scale = add(Setting.number("Scale", 1.0D, 0.5D, 2.0D));
    public final Setting showTool = add(Setting.bool("Show tool", true));
    public final Setting showGrowth = add(Setting.bool("Show growth", true));
    public final Setting showHealth = add(Setting.bool("Show health", true));
    public final Setting playerHealth = add(Setting.bool("Player health", true));

    public int lastW = 120, lastH = 28;
    private int guiW, guiH;

    /** What the card shows this frame. */
    private static final class Content {
        ItemStack icon = ItemStack.EMPTY;
        /** Another player's skin: the card shows their face where an item icon would be. */
        PlayerSkin face;
        String title = "";
        String line;
        int lineColour = MUTED;
        float progress = -1F;
        int barColour = WHITE;
        /** Health drains toward the right: the bar keeps its right end. Growth fills from the left. */
        boolean fromRight;
        /** The entity shown (null for a block). */
        Entity entity;
        /** What the bar belongs to: it glides within one target and snaps to a new one. */
        Object key;
    }

    private final Object fadeKey = new Object();
    private Content shown;          // last content, kept while the card fades out
    private float curW = -1F;
    private float curWV, barV;                     // velocities of the width and bar glides (iOS default spring)
    private long lastNs;
    /** The player kept on the card after the crosshair left them, until heldUntil. */
    private Entity held;
    private long heldUntil;
    private float barShown = -1F;
    private Object barFor;

    public TargetCardModule() {
        super("TargetCard", "HUD");
        this.enabled = true;
    }

    @Override
    public void renderHud(S1mp1eHudCtx c) {
        Minecraft mc = Minecraft.getInstance();
        GuiGraphicsExtractor g = c.g();
        Font font = c.font();
        guiW = g.guiWidth();
        guiH = g.guiHeight();
        long ns = net.minecraft.util.Util.getNanos();
        float dt = lastNs == 0L ? 0F : Math.min(0.1F, (ns - lastNs) / 1.0e9F);
        lastNs = ns;

        Content now = null;
        if (mc.gui.screen() == null) {
            Content hit = resolve(mc);
            if (hit != null && hit.entity != null) {
                // an entity under the crosshair always shows; a player stays HOLD_NS after the crosshair leaves them
                held = hit.entity instanceof Player ? hit.entity : null;
                heldUntil = ns + HOLD_NS;
                now = hit;
            } else if (held != null && ns < heldUntil && held.isAlive() && !held.isRemoved() && held.level() == mc.level) {
                now = entity(mc, held);   // live: their health keeps updating while the card waits (blocks don't take over)
            } else {
                held = null;
                now = hit;
            }
        }
        if (now != null) shown = now;
        float v = HudFade.visibility(fadeKey, now != null, false);
        if (v <= 0.004F || shown == null) {
            if (now == null) {
                shown = null;
                curW = -1F;
            }
            return;
        }
        Content k = shown;

        // size
        int textW = font.width(k.title);
        if (k.line != null) textW = Math.max(textW, font.width(k.line));
        textW = Math.max(textW, 48);
        boolean icon = !k.icon.isEmpty() || k.face != null;
        boolean bar = k.progress >= 0F;
        float targetW = PAD + (icon ? ICON + GAP : 0) + textW + PAD;
        float textH = 9 + (k.line != null ? LINE : 0);
        float body = Math.max(icon ? ICON : 0, textH);
        float h = PAD + body + (bar ? BAR_BELOW : PAD);
        if (curW < 0F) { curW = targetW; curWV = 0F; } else { float[] xv = com.seagull.liquidglass.client.animation.Ios.follow(curW, curWV, targetW, com.seagull.liquidglass.client.animation.Ios.DEFAULT, dt); curW = xv[0]; curWV = xv[1]; }
        if (k.progress >= 0F) {
            if (barShown < 0F || !java.util.Objects.equals(barFor, k.key)) { barShown = k.progress; barV = 0F; }
            else { float[] xv = com.seagull.liquidglass.client.animation.Ios.follow(barShown, barV, k.progress, com.seagull.liquidglass.client.animation.Ios.DEFAULT, dt); barShown = xv[0]; barV = xv[1]; }
            barFor = k.key;
        }
        float s = (float) scale.doubleValue;
        lastW = Math.round(curW * s);
        lastH = Math.round(h * s);

        float saved = HudFade.alpha;
        HudFade.alpha = saved * v;
        g.pose().pushMatrix();
        try {
            float x = hudX(), y = hudY();
            float k2 = HudFade.SCALE_FROM + (1F - HudFade.SCALE_FROM) * HudFade.easeOut(v);
            g.pose().translate(x + lastW * 0.5F, y + lastH * 0.5F);
            g.pose().scale(s * k2, s * k2);
            g.pose().translate(-curW * 0.5F, -h * 0.5F);
            float a = HudFade.alpha;
            GlassWidgets.panel(g, 0F, 0F, curW, h, 0.9F * a, GlassCorners.HOTBAR_RADIUS, 0.14F);

            float tx = PAD + (icon ? ICON + GAP : 0);
            float ty = PAD + Math.max(0F, ((icon ? ICON : 0) - textH) * 0.5F);
            int iy = Math.round(PAD + (body - ICON) * 0.5F);
            if (k.face != null) PlayerFaceExtractor.extractRenderState(g, k.face, PAD, iy, ICON, fade(WHITE, a));   // fades with the card
            else if (icon && a > 0.35F) g.item(k.icon, PAD, iy);
            HudText.draw(g, k.title, tx, ty, WHITE, false);
            if (k.line != null) HudText.draw(g, k.line, tx, ty + LINE, k.lineColour, false);
            if (bar) {
                // along the card's bottom like a slider's track; health keeps its right end, growth fills from the left
                float cy = h - TRACK_UP, x0 = TRACK_INSET, x1 = curW - TRACK_INSET;
                GlassWidgets.fillRound(g, x0, cy - TRACK_HALF, x1, cy + TRACK_HALF, fade(TRACK, a), TRACK_HALF);
                float fw = (x1 - x0) * Math.max(0F, Math.min(1F, barShown));
                if (fw > 0.05F) {
                    float w = Math.max(fw, 2F * TRACK_HALF);
                    float f0 = k.fromRight ? x1 - w : x0;
                    GlassWidgets.fillRound(g, f0, cy - TRACK_HALF, f0 + w, cy + TRACK_HALF, fade(k.barColour, a), TRACK_HALF);
                }
            }
        } finally {
            HudFade.alpha = saved;
            g.pose().popMatrix();
        }
    }

    private static int fade(int argb, float a) {
        return (Math.round(((argb >>> 24) & 0xFF) * a) << 24) | (argb & 0xFFFFFF);
    }

    // ---- what is under the crosshair ----

    private Content resolve(Minecraft mc) {
        HitResult hr = mc.hitResult;
        ClientLevel level = mc.level;
        Player p = mc.player;
        if (hr == null || level == null || p == null) return null;
        try {
            if (hr.getType() == HitResult.Type.BLOCK && hr instanceof BlockHitResult bhr) return block(level, p, bhr.getBlockPos());
            if (hr.getType() == HitResult.Type.ENTITY && hr instanceof EntityHitResult ehr) return entity(mc, ehr.getEntity());
        } catch (Throwable t) {
            dev.s1mp1e.client.ErrorOnce.report("Target card", t);
        }
        return null;
    }

    private Content block(ClientLevel level, Player p, BlockPos pos) {
        BlockState st = level.getBlockState(pos);
        if (st.isAir()) return null;
        Content k = new Content();
        k.key = pos.immutable();
        k.title = st.getBlock().getName().getString();
        ItemStack icon = st.getCloneItemStack(level, pos, false);
        if (icon.isEmpty()) icon = new ItemStack(st.getBlock().asItem());
        k.icon = icon;

        // growth first: on a crop it matters more than the (no) tool
        if (showGrowth.boolValue) {
            int age = -1, max = -1;
            if (st.getBlock() instanceof CropBlock crop) {
                age = crop.getAge(st);
                max = crop.getMaxAge();
            } else if (st.getBlock() instanceof NetherWartBlock || st.getBlock() instanceof SweetBerryBushBlock) {
                age = st.getValue(BlockStateProperties.AGE_3);
                max = 3;
            } else if (st.getBlock() instanceof CocoaBlock) {
                age = st.getValue(BlockStateProperties.AGE_2);
                max = 2;
            } else if (st.getBlock() instanceof StemBlock) {
                age = st.getValue(BlockStateProperties.AGE_7);
                max = 7;
            }
            if (max > 0) {
                float f = Math.max(0F, Math.min(1F, age / (float) max));
                k.progress = f;
                k.barColour = GROWTH;
                if (age >= max) {
                    k.line = "已成熟";
                    k.lineColour = GOOD;
                } else {
                    k.line = "成熟度 " + Math.round(f * 100F) + "%";
                }
                return k;
            }
        }
        if (showTool.boolValue) {
            String tool = st.is(BlockTags.MINEABLE_WITH_PICKAXE) ? "鎬" : st.is(BlockTags.MINEABLE_WITH_AXE) ? "斧"
                    : st.is(BlockTags.MINEABLE_WITH_SHOVEL) ? "鏟" : st.is(BlockTags.MINEABLE_WITH_HOE) ? "鋤" : null;
            if (st.requiresCorrectToolForDrops()) {
                if (p.hasCorrectToolForDrops(st)) {
                    k.line = "可以採集";   // (a ✓ falls back to a thin grey glyph in this font)
                    k.lineColour = GOOD;
                } else {
                    k.line = "需要 " + (tool != null ? tool : "合適工具");
                    k.lineColour = BAD;
                }
            } else if (tool != null) {
                k.line = "工具：" + tool;
            }
        }
        return k;
    }

    private Content entity(Minecraft mc, Entity e) {
        Content k = new Content();
        k.entity = e;
        k.key = e;
        k.title = e.getDisplayName().getString();
        if (e instanceof ItemEntity item) {
            k.icon = item.getItem().copyWithCount(1);
            int n = item.getItem().getCount();
            if (n > 1) k.line = "× " + n;
            return k;
        }
        if (e instanceof AbstractClientPlayer other) {
            // their face and their name (the account name: display names carry team prefixes and suffixes)
            k.face = other.getSkin();
            k.title = other.getName().getString();
        } else {
            k.icon = SpawnEggItem.byId(e.getType()).map(h -> new ItemStack(h.value())).orElse(ItemStack.EMPTY);
        }
        if (showHealth.boolValue && e instanceof LivingEntity le) {
            boolean other = e instanceof Player && e != mc.player;
            if (!other || playerHealth.boolValue) {
                float hp = le.getHealth(), max = le.getMaxHealth();
                // hearts, as the health bar counts them: 2 points a heart, a started heart shown as a half
                k.line = "♥ " + number((float) Math.ceil(hp - 0.001F) / 2F);
                k.lineColour = HEALTH;
                k.progress = max > 0F ? hp / max : 0F;
                k.barColour = HEALTH;
                k.fromRight = true;
            }
        }
        return k;
    }

    private static String number(float f) {
        float r = Math.round(f * 10F) / 10F;
        return r == (int) r ? Integer.toString((int) r) : String.format(Locale.ROOT, "%.1f", r);
    }

    // ---- HudBounds ----
    public int hudX() { return posX.intValue >= 0 ? posX.intValue : Math.max(0, (guiW - hudW()) / 2); }
    public int hudY() { return posY.intValue >= 0 ? posY.intValue : 4; }
    public void hudSetPos(int x, int y) { posX.setInt(x); posY.setInt(y); }
    public int hudW() { return lastW > 0 ? lastW : 120; }
    public int hudH() { return lastH > 0 ? lastH : 28; }
    public void hudResetPos() { posX.reset(); posY.reset(); }
    public String hudLabel() { return name; }
}
