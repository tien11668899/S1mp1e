package dev.s1mp1e.client.module;

import com.mojang.blaze3d.platform.GlStateManager;
import dev.s1mp1e.client.HudBounds;
import dev.s1mp1e.client.HudRenderer;
import dev.s1mp1e.client.Module;
import dev.s1mp1e.client.Setting;
import dev.s1mp1e.client.gui.GlassWidgets;
import dev.s1mp1e.client.hud.HudText;
import dev.s1mp1e.client.hud.HudFade;
import dev.s1mp1e.glass.render.GlassCorners;
import java.util.Locale;
import java.util.Objects;
import net.minecraft.block.BlockState;
import net.minecraft.block.CocoaBlock;
import net.minecraft.block.CropBlock;
import net.minecraft.block.NetherWartBlock;
import net.minecraft.block.StemBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawableHelper;
import net.minecraft.client.render.DiffuseLighting;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.util.Identifier;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.class_3558;
import dev.s1mp1e.glass.compat.Mc1132;
import org.lwjgl.opengl.GL11;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.states.property.Properties;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;

/**
 * Target card (Jade / WTHIT style): what the crosshair is on, in a small liquid-glass card at the top of the screen —
 * the block or creature with its icon and name, then one line of what matters about it:
 * <ul>
 *   <li>a block that needs a tool: whether what you hold will drop it ("需要 鎬" in red, "可以採集" in green), else
 *       which tool mines it;</li>
 *   <li>a crop, nether wart, cocoa or stem: how grown it is, with a thin bar ("已成熟" when ripe);</li>
 *   <li>a creature: its health in hearts (2 points a heart), with a thin bar that drains toward the right;</li>
 *   <li>another player: their face (skin and hat layer) and their name, then their health.</li>
 * </ul>
 * Bars run along the card's bottom like the option sliders' track (2.5 px, round ends). The card fades and scales in,
 * its width and bar glide as the content changes, and it fades out when the crosshair leaves; a player stays on the
 * card for 3 s after it (health still live; blocks under the crosshair do not take over).
 *
 * <p>1.13.2 port of the 26.3 module (from the 1.14.4 port): drawn under the legacy GL matrix (the HUD has no
 * MatrixStack here); the glass panel and the bar go through {@link HudGlass}'s ctx-aware helpers (they apply the HUD
 * fade themselves), the face blitted from the skin like the player list. 1.13.2 has no "mineable" block tags: the tool
 * named is the diamond tool that mines the block faster than a hand.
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
    private static final String[] TOOL_NAMES = { "鎬", "斧", "鏟", "鋤" };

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
    private static boolean warned;
    /** Diamond pickaxe, axe, shovel and hoe: which of them mines a block faster than a hand names its tool. */
    private static ItemStack[] tools;

    /** What the card shows this frame. */
    private static final class Content {
        ItemStack icon = ItemStack.EMPTY;
        /** Another player's skin: the card shows their face where an item icon would be. */
        Identifier face;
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
    public void renderHud() {
        try {
            draw();
        } catch (Throwable t) {
            // the HUD dispatcher swallows a module's errors silently: say it once
            if (!drawWarned) {
                drawWarned = true;
                StackTraceElement[] st = t.getStackTrace();
                System.out.println("[S1mp1e] target card draw: " + t + (st.length > 0 ? " at " + st[0] : "")
                        + (st.length > 1 ? " < " + st[1] : "") + (st.length > 2 ? " < " + st[2] : ""));
            }
        }
    }

    private static boolean drawWarned;

    private void draw() {
        MinecraftClient mc = MinecraftClient.getInstance();
        TextRenderer font = mc.textRenderer;
        guiW = Mc1132.scaledW();
        guiH = Mc1132.scaledH();
        long ns = System.nanoTime();
        float dt = lastNs == 0L ? 0F : Math.min(0.1F, (ns - lastNs) / 1.0e9F);
        lastNs = ns;

        Content now = null;
        if (mc.currentScreen == null) {
            Content hit = resolve(mc);
            if (hit != null && hit.entity != null) {
                // an entity under the crosshair always shows; a player stays HOLD_NS after the crosshair leaves them
                held = hit.entity instanceof PlayerEntity ? hit.entity : null;
                heldUntil = ns + HOLD_NS;
                now = hit;
            } else if (held != null && ns < heldUntil && held.isAlive() && !held.removed && held.world == mc.world) {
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
        int textW = font.getStringWidth(k.title);
        if (k.line != null) textW = Math.max(textW, font.getStringWidth(k.line));
        textW = Math.max(textW, 48);
        boolean icon = !k.icon.isEmpty() || k.face != null;
        boolean bar = k.progress >= 0F;
        float targetW = PAD + (icon ? ICON + GAP : 0) + textW + PAD;
        float textH = 9 + (k.line != null ? LINE : 0);
        float body = Math.max(icon ? ICON : 0, textH);
        float h = PAD + body + (bar ? BAR_BELOW : PAD);
        curW = curW < 0F ? targetW : curW + (targetW - curW) * (1F - (float) Math.exp(-dt / GLIDE_S));
        if (k.progress >= 0F) {
            if (barShown < 0F || !Objects.equals(barFor, k.key)) barShown = k.progress;
            else barShown += (k.progress - barShown) * (1F - (float) Math.exp(-dt / BAR_S));
            barFor = k.key;
        }
        float s = (float) scale.doubleValue;
        lastW = Math.round(curW * s);
        lastH = Math.round(h * s);

        float saved = HudFade.alpha;
        HudFade.alpha = saved * v;
        GlStateManager.pushMatrix();
        try {
            float x = hudX(), y = hudY();
            float k2 = HudFade.SCALE_FROM + (1F - HudFade.SCALE_FROM) * HudFade.easeOut(v);
            GlStateManager.translate(x + lastW * 0.5F, y + lastH * 0.5F, 0F);
            GlStateManager.scale(s * k2, s * k2, 1F);
            GlStateManager.translate(-curW * 0.5F, -h * 0.5F, 0F);
            float a = HudFade.alpha;
            // the glass and a whisper of dark scrim (both helpers apply the HUD fade themselves)
            HudGlass.glassBoxCtx(0F, 0F, curW, h, 0.9F);
            HudGlass.roundFillCtx(0F, 0F, curW, h, GlassCorners.HOTBAR_RADIUS, (Math.round(255F * 0.9F * 0.14F) << 24) | 0x1C1C1E);

            float tx = PAD + (icon ? ICON + GAP : 0);
            float ty = PAD + Math.max(0F, ((icon ? ICON : 0) - textH) * 0.5F);
            int iy = Math.round(PAD + (body - ICON) * 0.5F);
            if (k.face != null) {
                // the face and the hat layer, 8 x 8 each in the 64 x 64 skin; the colour's alpha fades it with the card
                mc.getTextureManager().bindTexture(k.face);
                GlStateManager.enableTexture();
                GlStateManager.enableBlend();
                GlStateManager.blendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ZERO);
                GlStateManager.color(1F, 1F, 1F, a);
                DrawableHelper.drawTexture(PAD, iy, 8.0F, 8.0F, 8, 8, ICON, ICON, 64.0F, 64.0F);
                DrawableHelper.drawTexture(PAD, iy, 40.0F, 8.0F, 8, 8, ICON, ICON, 64.0F, 64.0F);
                GlStateManager.color(1F, 1F, 1F, 1F);
                GlassWidgets.resetColorCache();
            }
            else if (icon && a > 0.35F) {
                // renderGuiItem manages its own GL state; prime the GUI light, then restore what the glass needs
                GlassWidgets.resetColorCache();
                GlStateManager.enableRescaleNormal();
                DiffuseLighting.enable();
                try {
                    Mc1132.itemRenderer().method_19376(k.icon, PAD, iy);   // renderGuiItem
                } finally {
                    DiffuseLighting.disable();
                    GlStateManager.disableRescaleNormal();
                }
                GlassWidgets.resetColorCache();
                GlStateManager.enableAlphaTest();
                GlStateManager.enableBlend();
            }
            HudText.draw(k.title, tx, ty, WHITE, false);
            if (k.line != null) HudText.draw(k.line, tx, ty + LINE, k.lineColour, false);
            if (bar) {
                // along the card's bottom like a slider's track; health keeps its right end, growth fills from the left
                float cy = h - TRACK_UP, x0 = TRACK_INSET, x1 = curW - TRACK_INSET;
                HudGlass.roundFillCtx(x0, cy - TRACK_HALF, x1, cy + TRACK_HALF, TRACK_HALF, TRACK);
                float fw = (x1 - x0) * Math.max(0F, Math.min(1F, barShown));
                if (fw > 0.05F) {
                    float w = Math.max(fw, 2F * TRACK_HALF);
                    float f0 = k.fromRight ? x1 - w : x0;
                    HudGlass.roundFillCtx(f0, cy - TRACK_HALF, f0 + w, cy + TRACK_HALF, TRACK_HALF, k.barColour);
                }
            }
        } finally {
            HudFade.alpha = saved;
            GlStateManager.popMatrix();
        }
    }

    // ---- what is under the crosshair ----

    private Content resolve(MinecraftClient mc) {
        BlockHitResult hr = mc.result;   // 1.13.2: one hit result class for blocks and entities
        ClientWorld world = mc.world;
        PlayerEntity p = mc.player;
        if (hr == null || world == null || p == null) return null;
        try {
            if (hr.type == BlockHitResult.Type.BLOCK) return block(world, p, hr.getBlockPos());
            if (hr.type == BlockHitResult.Type.ENTITY && hr.entity != null) return entity(mc, hr.entity);
        } catch (Throwable t) {
            if (!warned) {
                warned = true;
                System.out.println("[S1mp1e] target card: " + t);
            }
        }
        return null;
    }

    private Content block(ClientWorld world, PlayerEntity p, BlockPos pos) {
        BlockState st = world.getBlockState(pos);
        if (st.isAir()) return null;
        Content k = new Content();
        k.key = pos.toImmutable();
        k.title = st.getBlock().method_16600().getString();   // the block's name
        ItemStack icon = st.getBlock().getPickBlock(world, pos, st);
        if (icon.isEmpty()) icon = new ItemStack(st.getBlock().getItem());
        k.icon = icon;

        // growth first: on a crop it matters more than the (no) tool
        if (showGrowth.boolValue) {
            int age = -1, max = -1;
            if (st.getBlock() instanceof CropBlock) {
                CropBlock crop = (CropBlock) st.getBlock();
                age = st.getProperty(crop.getAge());   // (the age property)
                max = crop.getMaxAge();
            } else if (st.getBlock() instanceof NetherWartBlock) {   // (no sweet berries before 1.14)
                age = st.getProperty(Properties.AGE_3);
                max = 3;
            } else if (st.getBlock() instanceof CocoaBlock) {
                age = st.getProperty(Properties.AGE_2);
                max = 2;
            } else if (st.getBlock() instanceof StemBlock) {
                age = st.getProperty(Properties.AGE_7);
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
            String tool = tool(st);
            if (!st.getMaterial().doesBlockMovement()) {   // legacy yarn's name for "no tool needed"
                if (p.method_13265(st)) {   // canHarvest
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

    /** The tool that mines this block: the first diamond tool (pickaxe, axe, shovel, hoe) faster than a hand on it. */
    private static String tool(BlockState st) {
        if (tools == null) {
            tools = new ItemStack[] { new ItemStack(Items.DIAMOND_PICKAXE), new ItemStack(Items.DIAMOND_AXE),
                    new ItemStack(Items.DIAMOND_SHOVEL), new ItemStack(Items.DIAMOND_HOE) };
        }
        for (int i = 0; i < tools.length; i++) {
            if (tools[i].getBlockBreakingSpeed(st) > 1.0F) return TOOL_NAMES[i];
        }
        return null;
    }

    private Content entity(MinecraftClient mc, Entity e) {
        Content k = new Content();
        k.entity = e;
        k.key = e;
        k.title = e.getName().getString();
        if (e instanceof ItemEntity) {
            ItemEntity item = (ItemEntity) e;
            k.icon = item.getItemStack().copy();
            k.icon.setCount(1);
            int n = item.getItemStack().getCount();
            if (n > 1) k.line = "× " + n;
            return k;
        }
        if (e instanceof AbstractClientPlayerEntity) {
            // their face and their name (the account name: display names carry team prefixes and suffixes)
            AbstractClientPlayerEntity other = (AbstractClientPlayerEntity) e;
            k.face = other.getCapeId();   // legacy yarn mislabels these: getCapeId is the skin (javap: DefaultSkinHelper fallback)
            k.title = other.getName().getString();
        } else {
            class_3558 egg = class_3558.method_16126(e.method_15557());   // SpawnEggItem.forEntity(getType)
            k.icon = egg != null ? new ItemStack(egg) : ItemStack.EMPTY;
        }
        if (showHealth.boolValue && e instanceof LivingEntity) {
            LivingEntity le = (LivingEntity) e;
            boolean other = e instanceof PlayerEntity && e != mc.player;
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
