package dev.s1mp1e.client.module;

import com.mojang.blaze3d.platform.InputConstants;
import dev.s1mp1e.client.HudBounds;
import dev.s1mp1e.client.HudRenderer;
import dev.s1mp1e.client.Module;
import dev.s1mp1e.client.S1mp1eHudCtx;
import dev.s1mp1e.client.Setting;
import dev.s1mp1e.client.hud.HudFade;
import dev.s1mp1e.client.hud.HudGlass;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.NonNullList;
import net.minecraft.world.item.ItemStack;

/**
 * Hold a key (default Tab) to PEEK your own main inventory without opening the inventory screen: the 27
 * main slots (the three rows above the hotbar) as item icons on a liquid-glass panel.
 *
 * <p><b>Position.</b> It is a {@link HudBounds} module, so it shows as a draggable box in the HUD editor
 * (which draws the box from {@link #hudX}/{@link #hudY}/{@link #hudW}/{@link #hudH} — it never needs the
 * peek key held). {@code X}/{@code Y} default to {@code -1} = AUTO (horizontally centred, just above the
 * hotbar); the moment you drag it in the editor they become an absolute position, and "reset" returns it to
 * auto. So it can be placed anywhere, yet still centres itself on any screen size until you move it.
 *
 * <p><b>26.2 port.</b> {@code DrawContext.drawItem/drawItemInSlot} → {@code g.item/g.itemDecorations}; the
 * mc1211 raw-GL shader/lighting priming after the glass is gone (26.2 is deferred — the glass is just an
 * earlier render state, it can't corrupt item state). {@code inventory.main} → {@code getNonEquipmentItems()}
 * (same 0-8 hotbar / 9-35 main layout). {@code currentScreen} → {@code mc.gui.screen()}.
 *
 * <p><b>Fair play.</b> Reads the local player's own inventory — information you already have.
 * OBSERVE-ONLY: it never moves, swaps, uses, or drops anything, and only polls whether the peek key is held.
 */
public final class InventoryHudModule extends Module implements HudBounds, HudRenderer {

    private static final int SLOT = 18;         // 16px icon + 2px gap
    private static final int COLS = 9, ROWS = 3, PAD = 4;

    public final Setting key   = add(Setting.key("Key", 43));   // SDL scancode TAB (26.3 uses SDL)
    public final Setting scale = add(Setting.number("Scale", 1.0D, 0.5D, 2.0D));
    public final Setting posX  = add(Setting.integer("X", -1, -1, 4000));            // -1 = auto-centre
    public final Setting posY  = add(Setting.integer("Y", -1, -1, 4000));            // -1 = auto (above hotbar)
    public final Setting bg    = add(Setting.bool("Background", true));
    public int lastW = 170, lastH = 62;

    public InventoryHudModule() { super("InventoryHUD", "HUD"); this.enabled = false; }

    private float sc()     { return (float) scale.doubleValue; }
    private int panelW()   { return Math.round((COLS * SLOT + PAD * 2) * sc()); }
    private int panelH()   { return Math.round((ROWS * SLOT + PAD * 2) * sc()); }

    /** Effective top-left X: the setting if placed (>=0), else horizontally centred for this screen. */
    private int effX() {
        if (posX.intValue >= 0) return posX.intValue;
        return (Minecraft.getInstance().getWindow().getGuiScaledWidth() - panelW()) / 2;
    }
    /** Effective top-left Y: the setting if placed (>=0), else floated just above the hotbar. */
    private int effY() {
        if (posY.intValue >= 0) return posY.intValue;
        return Minecraft.getInstance().getWindow().getGuiScaledHeight() - 45 - panelH();
    }

    /** Identity key for the peek (key held) fade in {@link HudFade}. */
    private static final Object PEEK = new Object();

    @Override
    public void renderHud(S1mp1eHudCtx c) {
        // visibility (incl. the fade-out after switching off) is decided by HudDriverMixin via HudFade
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;                 // F1 handled by HudDriverMixin
        int k = key.intValue;
        // Peek while the key is held (never over a real screen). Holding / releasing fades + grows the panel in and
        // out instead of popping it; the item icons fade with it (GuiItemAlphaMixin).
        boolean held = k > 0 && mc.gui.screen() == null && InputConstants.isKeyDown(k);
        float kv = HudFade.visibility(PEEK, held);
        if (mc.gui.screen() != null || kv <= 0.004f) return;   // real inventory / a screen is open -> don't double up

        GuiGraphicsExtractor g = c.g();
        float sc = sc();
        int pw = panelW(), ph = panelH();
        lastW = pw; lastH = ph;
        int x0 = effX(), y0 = effY();

        float saved = HudFade.alpha;
        HudFade.alpha = saved * kv;
        g.pose().pushMatrix();
        try {
            if (kv < 1f) {
                float s = HudFade.SCALE_FROM + (1f - HudFade.SCALE_FROM) * HudFade.easeOut(kv);
                float cx = x0 + pw * 0.5f, cy = y0 + ph * 0.5f;
                g.pose().translate(cx, cy);
                g.pose().scale(s, s);
                g.pose().translate(-cx, -cy);
            }
            if (bg.boolValue) HudGlass.glassBox(g, x0, y0, x0 + pw, y0 + ph, 0.9f);

            g.pose().pushMatrix();
            // the items fade with the panel (GuiItemAlphaMixin carries the alpha to the item atlas blit; the count and
            // durability bar are text / fills and take it directly)
            dev.s1mp1e.client.gui.GuiAlpha.push(HudFade.alpha);
            try {
                g.pose().translate(x0, y0);
                g.pose().scale(sc, sc);
                LocalPlayer p = mc.player;
                NonNullList<ItemStack> main = p.getInventory().getNonEquipmentItems();
                for (int i = 0; i < COLS * ROWS; i++) {
                    ItemStack st = main.get(9 + i);   // 0-8 hotbar, 9-35 the three main rows
                    if (st == null || st.isEmpty()) continue;
                    int ix = PAD + (i % COLS) * SLOT + 1, iy = PAD + (i / COLS) * SLOT + 1;
                    g.item(p, st, ix, iy, 0);
                    g.itemDecorations(c.font(), st, ix, iy);
                }
            } finally {
                dev.s1mp1e.client.gui.GuiAlpha.pop();
                g.pose().popMatrix();
            }
        } finally {
            g.pose().popMatrix();
            HudFade.alpha = saved;
        }
    }

    // ---- HudBounds (draggable box in the HUD editor; auto-centres until placed) ----
    public int hudX() { return effX(); }
    public int hudY() { return effY(); }
    public void hudSetPos(int x, int y) { posX.setInt(Math.max(0, x)); posY.setInt(Math.max(0, y)); }
    public int hudW() { lastW = panelW(); return lastW; }
    public int hudH() { lastH = panelH(); return lastH; }
    public void hudResetPos() { posX.setInt(-1); posY.setInt(-1); }   // back to auto-centre
    public String hudLabel() { return name; }
}
